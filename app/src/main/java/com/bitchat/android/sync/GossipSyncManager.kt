package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.mesh.GroupMessagePacketPolicy
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.util.hexNibbleOrNegative
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.sync.Mutex

/**
 * Gossip-based synchronization manager using on-demand GCS filters.
 * Tracks seen public packets (ANNOUNCE, broadcast MESSAGE, opaque GROUP_MESSAGE) and periodically requests sync
 * from neighbors. Responds to REQUEST_SYNC by sending missing packets.
 */
class GossipSyncManager(
    private val myPeerID: String,
    private val scope: CoroutineScope,
    private val configProvider: ConfigProvider,
    private val hasPeersProvider: () -> Boolean = { true },
    private val syncIntervalProvider: () -> Long = { DEFAULT_SYNC_INTERVAL_MS },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val syncIntervalFlow: Flow<Long>? = null,
    private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() }
) {
    interface Delegate {
        fun sendPacket(packet: BitchatPacket)
        fun sendPacketToPeer(peerID: String, packet: BitchatPacket)
        fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket
    }

    interface ConfigProvider {
        fun seenCapacity(): Int // max packets we sync per request (cap across types)
        fun gcsMaxBytes(): Int
        fun gcsTargetFpr(): Double // percent -> 0.0..1.0
    }

    companion object {
        private const val TAG = "GossipSyncManager"
        private const val GROUP_MESSAGE_CAPACITY = 200
        private const val GROUP_MESSAGE_MAX_BYTES = 4 * 1024 * 1024
        private val SYNCED_TYPES = SyncTypeFlags.PUBLIC_MESSAGES.union(SyncTypeFlags.GROUP_MESSAGE)
        const val DEFAULT_SYNC_INTERVAL_MS: Long = 30_000L
        const val FOREGROUND_LOW_BATTERY_SYNC_INTERVAL_MS: Long = 60_000L

        /**
         * Keep foreground missed-message recovery responsive (30 s default; 60 s under
         * foreground low-battery modes) and reserve 120–300 s scaling for background operation.
         */
        fun recommendedSyncIntervalMs(profile: PowerManager.RuntimePerformanceProfile): Long =
            when {
                profile.isBackground && profile.mode == PowerManager.PowerMode.ULTRA_LOW_POWER -> 300_000L
                profile.isBackground && profile.mode == PowerManager.PowerMode.POWER_SAVER -> 180_000L
                profile.isBackground -> 120_000L
                profile.mode == PowerManager.PowerMode.POWER_SAVER ||
                    profile.mode == PowerManager.PowerMode.ULTRA_LOW_POWER -> FOREGROUND_LOW_BATTERY_SYNC_INTERVAL_MS
                else -> DEFAULT_SYNC_INTERVAL_MS
            }
    }

    var delegate: Delegate? = null

    private val myPeerIDBytes: ByteArray = MeshPacketUtils.hexStringToByteArray(myPeerID)

    // Defaults (configurable constants)
    private val defaultMaxBytes = SyncDefaults.DEFAULT_FILTER_BYTES
    private val defaultFpr = SyncDefaults.DEFAULT_FPR_PERCENT

    // Stored packets for sync:
    // - broadcast messages: keep up to seenCapacity() most recent, keyed by packetId
    private val messages = LinkedHashMap<String, BitchatPacket>()
    // - private-group ciphertext: relayed without membership, in its own bounded store
    private val groupMessages = LinkedHashMap<String, BitchatPacket>()
    // - announcements: only keep latest per sender peerID
    private val latestAnnouncementByPeer = ConcurrentHashMap<String, Pair<String, BitchatPacket>>()

    // Snapshot & GCS payload cache invalidated on any packet/config change
    private val stateVersion = AtomicLong(0L)
    private val snapshotCacheLock = Any()
    private var cachedSnapshotVersion: Long = -1L
    private var cachedSnapshotExpiresAtWallMs: Long = Long.MAX_VALUE
    private var cachedTypes: SyncTypeFlags? = null
    private var cachedCap: Int = -1
    private var cachedMaxBytes: Int = -1
    private var cachedFpr: Double = Double.NaN
    private var cachedSnapshot: SyncSnapshot? = null
    private var cachedGcsPayload: ByteArray? = null

    private val responseMutex = Mutex()
    private var responseJob: Job? = null
    private var periodicJob: Job? = null
    private var cleanupJob: Job? = null
    private val cleanupWakeup = Channel<Unit>(Channel.CONFLATED)

    private fun invalidateSnapshotCache(clearReferences: Boolean = false) {
        stateVersion.incrementAndGet()
        if (clearReferences) {
            synchronized(snapshotCacheLock) {
                cachedSnapshotVersion = -1L
                cachedSnapshotExpiresAtWallMs = Long.MAX_VALUE
                cachedSnapshot = null
                cachedGcsPayload = null
            }
        }
    }

    fun start() {
        periodicJob?.cancel()
        var lastTickMonoMs = monotonicClockMs()
        periodicJob = scope.launch(ioDispatcher) {
            val intervalFlow = syncIntervalFlow
            if (intervalFlow != null) {
                intervalFlow.distinctUntilChanged().collectLatest { rawIntervalMs ->
                    val intervalMs = rawIntervalMs.coerceAtLeast(1_000L)
                    while (isActive) {
                        try {
                            // Preserve elapsed time across profile changes instead of restarting
                            // the full timer when returning to the foreground.
                            val elapsedMs = (monotonicClockMs() - lastTickMonoMs).coerceAtLeast(0L)
                            val remainingMs = (intervalMs - elapsedMs).coerceAtLeast(0L)
                            if (remainingMs > 0L) {
                                delay(remainingMs)
                            }
                            lastTickMonoMs = monotonicClockMs()
                            if (hasPeersProvider()) {
                                sendRequestSync()
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { Log.e(TAG, "Periodic sync error: ${e.message}") }
                    }
                }
            } else {
                while (isActive) {
                    try {
                        val intervalMs = syncIntervalProvider().coerceAtLeast(1_000L)
                        delay(intervalMs)
                        lastTickMonoMs = monotonicClockMs()
                        if (hasPeersProvider()) {
                            sendRequestSync()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { Log.e(TAG, "Periodic sync error: ${e.message}") }
                }
            }
        }

        // Demand-driven cleanup of stale announcements: sleeps with zero wakeups while empty.
        cleanupJob?.cancel()
        cleanupJob = scope.launch(ioDispatcher) {
            while (isActive) {
                try {
                    if (latestAnnouncementByPeer.isEmpty()) {
                        cleanupWakeup.receive()
                        continue
                    }
                    delay(com.bitchat.android.util.AppConstants.Sync.CLEANUP_INTERVAL_MS)
                    pruneStaleAnnouncements()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.e(TAG, "Periodic cleanup error: ${e.message}") }
            }
        }
    }

    @Synchronized
    fun stop() {
        responseJob?.cancel(); responseJob = null
        periodicJob?.cancel(); periodicJob = null
        cleanupJob?.cancel(); cleanupJob = null
    }

    @Synchronized
    fun clear() {
        responseJob?.cancel(); responseJob = null
        synchronized(messages) {
            messages.clear()
        }
        synchronized(groupMessages) {
            groupMessages.clear()
        }
        latestAnnouncementByPeer.clear()
        invalidateSnapshotCache(clearReferences = true)
        Log.d(TAG, "Cleared all gossip sync messages and announcements")
    }

    fun scheduleInitialSync(delayMs: Long = 5_000L) {
        scope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (hasPeersProvider()) {
                sendRequestSync()
            }
        }
    }

    fun scheduleInitialSyncToPeer(peerID: String, delayMs: Long = 5_000L) {
        scope.launch(Dispatchers.IO) {
            delay(delayMs)
            sendRequestSyncToPeer(peerID)
        }
    }

    fun onPublicPacketSeen(packet: BitchatPacket) {
        // Only ANNOUNCE, broadcast MESSAGE or broadcast GROUP_MESSAGE
        val mt = MessageType.fromValue(packet.type)
        val isBroadcast = packet.recipientID == null || packet.recipientID.contentEquals(SpecialRecipients.BROADCAST)
        val isBroadcastMessage = mt == MessageType.MESSAGE && isBroadcast
        val isGroupMessage = mt == MessageType.GROUP_MESSAGE && isBroadcast
        val isAnnouncement = (mt == MessageType.ANNOUNCE)
        if (!isBroadcastMessage && !isGroupMessage && !isAnnouncement) return
        // Old group packets would only take sync slots that public messages need.
        if (isGroupMessage && !GroupMessagePacketPolicy.isFresh(packet, wallClockMs())) return

        val idBytes = PacketIdUtil.computeIdBytes(packet)
        val id = idBytes.toHexString()

        if (isBroadcastMessage || isGroupMessage) {
            val store = if (isGroupMessage) groupMessages else messages
            val cap = if (isGroupMessage) {
                GROUP_MESSAGE_CAPACITY
            } else {
                configProvider.seenCapacity().coerceAtLeast(1)
            }
            synchronized(store) {
                store[id] = packet
                // Enforce capacity (remove oldest when exceeded)
                while (store.size > cap) {
                    val it = store.entries.iterator()
                    if (it.hasNext()) { it.next(); it.remove() } else break
                }
                if (isGroupMessage) trimGroupMessagesLocked()
            }
            invalidateSnapshotCache()
        } else if (isAnnouncement) {
            // Ignore stale announcements older than STALE_PEER_TIMEOUT
            val now = wallClockMs()
            val age = now - packet.timestamp.toLong()
            if (age > com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                Log.d(TAG, "Ignoring stale ANNOUNCE (age=${age}ms > ${com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS}ms)")
                return
            }
            // senderID is fixed-size 8 bytes; map to hex string for key
            val sender = packet.senderID.toHexString()
            latestAnnouncementByPeer[sender] = id to packet
            // Enforce capacity (remove oldest when exceeded)
            val cap = configProvider.seenCapacity().coerceAtLeast(1)
            while (latestAnnouncementByPeer.size > cap) {
                val it = latestAnnouncementByPeer.entries.iterator()
                if (it.hasNext()) { it.next(); it.remove() } else break
            }
            invalidateSnapshotCache()
            cleanupWakeup.trySend(Unit)
        }
    }

    private fun sendRequestSync() {
        val payload = buildGcsPayload()

        val packet = BitchatPacket(
            type = MessageType.REQUEST_SYNC.value,
            senderID = myPeerIDBytes,
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS // neighbors only
        )
        // Sign and broadcast
        val signed = delegate?.signPacketForBroadcast(packet) ?: packet
        delegate?.sendPacket(signed)
    }

    private fun sendRequestSyncToPeer(peerID: String) {
        val payload = buildGcsPayload()

        val packet = BitchatPacket(
            type = MessageType.REQUEST_SYNC.value,
            senderID = myPeerIDBytes,
            recipientID = MeshPacketUtils.hexStringToByteArray(peerID),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS // neighbor only
        )
        Log.d(TAG, "Sending sync request to $peerID (${payload.size} bytes)")
        // Sign and send directly to peer
        val signed = delegate?.signPacketForBroadcast(packet) ?: packet
        delegate?.sendPacketToPeer(peerID, signed)
    }

    @Synchronized
    fun handleRequestSync(fromPeerID: String, request: RequestSyncPacket) {
        // Decode GCS into sorted set for membership checks
        val sorted = GCSFilter.decodeToSortedSet(request.p, request.m, request.data)
        fun mightContain(id: ByteArray): Boolean {
            val v = GCSFilter.h64(id) % request.m
            val nonZeroV = if (v == 0L) 1L else v
            return GCSFilter.contains(sorted, nonZeroV)
        }

        // The same bounded window is advertised and offered. Otherwise every request
        // incorrectly treats older packets omitted from the filter as missing forever.
        if (!responseMutex.tryLock()) return
        // Peers that predate typed requests only understand public messages.
        val requestedTypes = request.types ?: SyncTypeFlags.PUBLIC_MESSAGES
        responseJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val missing = buildSyncSnapshot(requestedTypes).packets
                    .filter { (id, _) -> !mightContain(hexToBytes(id)) }
                    .sortedWith(compareBy<Pair<String, BitchatPacket>> {
                        if (it.second.type == MessageType.ANNOUNCE.value) 0 else 1
                    }.thenBy { it.second.timestamp }.thenBy { it.first })
                missing.forEachIndexed { index, (_, packet) ->
                    if (index > 0) delay(20L)
                    ensureActive()
                    delegate?.sendPacketToPeer(
                        fromPeerID,
                        packet.copy(ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS)
                    )
                }
            } finally {
                responseMutex.unlock()
            }
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = if (hex.length % 2 == 0) hex else "0$hex"
        val out = ByteArray(clean.length ushr 1)
        var i = 0
        var pos = 0
        while (pos < clean.length) {
            val hi = hexNibbleOrNegative(clean[pos]).coerceAtLeast(0)
            val lo = hexNibbleOrNegative(clean[pos + 1]).coerceAtLeast(0)
            out[i++] = ((hi shl 4) or lo).toByte()
            pos += 2
        }
        return out
    }

    private data class SyncSnapshot(
        val packets: List<Pair<String, BitchatPacket>>,
        val filter: GCSFilter.Params
    )

    private fun buildSyncSnapshot(types: SyncTypeFlags): SyncSnapshot {
        val maxBytes = try { configProvider.gcsMaxBytes() } catch (_: Exception) { defaultMaxBytes }
        val fpr = try { configProvider.gcsTargetFpr() } catch (_: Exception) { defaultFpr }
        val cap = configProvider.seenCapacity().coerceAtLeast(1)
        val now = wallClockMs()
        val version = stateVersion.get()

        synchronized(snapshotCacheLock) {
            val existing = cachedSnapshot
            if (existing != null &&
                cachedSnapshotVersion == version &&
                now <= cachedSnapshotExpiresAtWallMs &&
                cachedTypes == types &&
                cachedCap == cap &&
                cachedMaxBytes == maxBytes &&
                cachedFpr == fpr
            ) {
                return existing
            }
        }

        val maxAnnouncementAgeMs = com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS
        var earliestExpiryWallMs = Long.MAX_VALUE
        val announcements = HashMap<String, Pair<String, BitchatPacket>>()
        val storedAnnouncements = if (types.contains(MessageType.ANNOUNCE)) latestAnnouncementByPeer else emptyMap()
        for ((peer, pair) in storedAnnouncements.entries) {
            val ts = pair.second.timestamp.toLong()
            if (now - ts <= maxAnnouncementAgeMs) {
                announcements[peer] = pair
                val expiresAt = ts + maxAnnouncementAgeMs
                if (expiresAt < earliestExpiryWallMs) {
                    earliestExpiryWallMs = expiresAt
                }
            }
        }
        val candidates = announcements.values.toMutableList()
        if (types.contains(MessageType.MESSAGE)) {
            synchronized(messages) {
                candidates.addAll(messages.entries.map { it.key to it.value })
            }
        }
        if (types.contains(MessageType.GROUP_MESSAGE)) {
            synchronized(groupMessages) {
                // Nothing else ages group messages out, and iOS drops them after six hours.
                groupMessages.values.removeAll { !GroupMessagePacketPolicy.isFresh(it, now) }
                for ((id, packet) in groupMessages) {
                    candidates.add(id to packet)
                    earliestExpiryWallMs =
                        minOf(earliestExpiryWallMs, GroupMessagePacketPolicy.expiresAtMs(packet))
                }
            }
        }
        // Stable tie-breaking makes equal caches advertise the same window on different nodes.
        candidates.sortWith(compareByDescending<Pair<String, BitchatPacket>> { it.second.timestamp }
            .thenBy { it.first })
        val limit = minOf(cap, GCSFilter.estimateMaxElementsForSize(maxBytes, GCSFilter.deriveP(fpr)))
        val selectedById = linkedMapOf<String, BitchatPacket>()
        for ((id, packet) in candidates) {
            if (id in selectedById) continue
            val announcement = if (packet.type == MessageType.MESSAGE.value) {
                val sender = packet.senderID.toHexString()
                announcements[sender]?.takeUnless { it.first in selectedById }
            } else null
            val required = if (announcement == null) 1 else 2
            if (selectedById.size + required > limit) continue
            // Keep every prefix dependency-closed: filter encoding may trim its tail.
            if (announcement != null) selectedById[announcement.first] = announcement.second
            selectedById[id] = packet
        }
        val selected = selectedById.entries.map { it.key to it.value }
        val filter = GCSFilter.buildFilter(selected.map { hexToBytes(it.first) }, maxBytes, fpr)
        // buildFilter can trim further to meet its byte budget. Offer exactly what it encoded.
        val encodedCount = (filter.m ushr filter.p).toInt().coerceIn(0, selected.size)
        val snapshot = SyncSnapshot(selected.take(encodedCount), filter)

        synchronized(snapshotCacheLock) {
            if (stateVersion.get() == version) {
                cachedSnapshotVersion = version
                cachedSnapshotExpiresAtWallMs = earliestExpiryWallMs
                cachedTypes = types
                cachedCap = cap
                cachedMaxBytes = maxBytes
                cachedFpr = fpr
                cachedSnapshot = snapshot
                cachedGcsPayload = null
            }
        }
        return snapshot
    }

    private fun buildGcsPayload(): ByteArray {
        val snapshot = buildSyncSnapshot(SYNCED_TYPES)
        synchronized(snapshotCacheLock) {
            if (cachedSnapshot === snapshot) {
                cachedGcsPayload?.let { return it }
            }
        }
        val params = snapshot.filter
        val encoded = RequestSyncPacket(
            p = params.p,
            m = params.m.coerceAtLeast(1),
            data = params.data,
            types = SYNCED_TYPES
        ).encode()
        synchronized(snapshotCacheLock) {
            if (cachedSnapshot === snapshot) {
                cachedGcsPayload = encoded
            }
        }
        return encoded
    }

    // Periodically remove stale announcements and all their messages
    private fun pruneStaleAnnouncements() {
        val now = wallClockMs()
        val stalePeers = mutableListOf<String>()

        // Identify stale announcements by age
        for ((peerID, pair) in latestAnnouncementByPeer.entries) {
            val pkt = pair.second
            val age = now - pkt.timestamp.toLong()
            if (age > com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                stalePeers.add(peerID)
            }
        }

        if (stalePeers.isEmpty()) return

        // Remove announcements and their messages
        var totalPrunedMsgs = 0
        for (peerID in stalePeers) {
            // Count messages to be pruned for logging
            val toRemove = mutableListOf<String>()
            synchronized(messages) {
                for ((id, message) in messages) {
                    val sender = message.senderID.toHexString()
                    if (sender == peerID) toRemove.add(id)
                }
            }
            totalPrunedMsgs += toRemove.size

            // Reuse existing removal which also clears announcement entry
            removeAnnouncementForPeer(peerID)
        }

        Log.d(TAG, "Pruned ${stalePeers.size} stale announcements and $totalPrunedMsgs messages")
    }

    /** Drops group messages of a peer who announced that they are leaving the mesh. */
    fun removeGroupMessagesFrom(peerID: String) {
        val key = peerID.lowercase()
        val changed = synchronized(groupMessages) {
            groupMessages.values.removeAll { it.senderID.toHexString() == key }
        }
        if (changed) invalidateSnapshotCache()
    }

    /** Anyone can flood opaque group messages, so bound them by size as well as by number. */
    private fun trimGroupMessagesLocked() {
        var excess = groupMessages.values.sumOf { it.payload.size } - GROUP_MESSAGE_MAX_BYTES
        val oldestFirst = groupMessages.values.iterator()
        while (excess > 0 && oldestFirst.hasNext()) {
            excess -= oldestFirst.next().payload.size
            oldestFirst.remove()
        }
    }

    // Explicitly remove stored announcement for a given peer (hex ID)
    fun removeAnnouncementForPeer(peerID: String) {
        val key = peerID.lowercase()
        val removedAnnouncement = latestAnnouncementByPeer.remove(key) != null
        if (removedAnnouncement) {
            Log.d(TAG, "Removed stored announcement for peer $peerID")
        }

        // Collect IDs to remove first to avoid modifying collection while iterating
        val idsToRemove = mutableListOf<String>()
        synchronized(messages) {
            for ((id, message) in messages) {
                val sender = message.senderID.toHexString()
                if (sender == key) {
                    idsToRemove.add(id)
                }
            }
            for (id in idsToRemove) {
                messages.remove(id)
            }
        }
        // Group messages stay: members who were away still need them after the sender is gone.

        if (removedAnnouncement || idsToRemove.isNotEmpty()) {
            invalidateSnapshotCache()
        }
        if (idsToRemove.isNotEmpty()) {
            Log.d(TAG, "Pruned ${idsToRemove.size} messages with senders without announcements")
        }
    }
}
