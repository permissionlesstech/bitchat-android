package com.bitchat.android.sync

import android.content.Context
import android.util.Log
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
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Gossip-based synchronization manager using on-demand GCS filters.
 *
 * Tracks public packets (ANNOUNCE, broadcast MESSAGE, broadcast FRAGMENT/FILE_TRANSFER,
 * GROUP_MESSAGE, PREKEY_BUNDLE) and periodically requests sync from neighbors with one
 * type-scoped REQUEST_SYNC per packet class, matching iOS SyncTypeFlags. Board posts are
 * served from [boardPacketsProvider] to peers that advertise board support.
 *
 * Responses are paced and limited to the same bounded, dependency-closed window that the
 * responder would advertise itself, so identical caches converge to no traffic.
 */
class GossipSyncManager(
    private val myPeerID: String,
    private val scope: CoroutineScope,
    private val configProvider: ConfigProvider,
    context: Context? = null,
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
        const val DEFAULT_SYNC_INTERVAL_MS: Long = 30_000L
        const val FOREGROUND_LOW_BATTERY_SYNC_INTERVAL_MS: Long = 60_000L
        const val PUBLIC_MESSAGE_MAX_AGE_MS = 6 * 60 * 60 * 1000L
        const val FRAGMENT_MAX_AGE_MS = 15 * 60 * 1000L
        const val PUBLIC_PACKET_FUTURE_SKEW_MS = 10 * 60 * 1000L
        private const val ARCHIVE_FILE = "gossip-public-history.bin"
        private const val MAX_GROUP_PACKETS = 200
        private const val MAX_BOARD_PACKETS = 200
        private const val RESPONSE_PACING_MS = 20L
        private const val RESPONSE_WINDOW_MS = 30_000L
        private const val MAX_RESPONSES_PER_WINDOW = 8
        private const val MAX_RATE_TRACKED_PEERS = 256

        /** Type scopes sent in each periodic broadcast round, one REQUEST_SYNC each. */
        internal val PERIODIC_SCOPES = listOf(
            SyncTypeFlags.PUBLIC_MESSAGES,
            SyncTypeFlags.FRAGMENT,
            SyncTypeFlags.FILE_TRANSFER,
            SyncTypeFlags.GROUP_MESSAGE.union(SyncTypeFlags.fromMessageTypes(MessageType.PREKEY_BUNDLE))
        )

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

    /** Supplies signed board posts; board packets are not cached here. */
    var boardPacketsProvider: (() -> List<BitchatPacket>)? = null

    private val myPeerIDBytes: ByteArray = MeshPacketUtils.hexStringToByteArray(myPeerID)

    // Defaults (configurable constants)
    private val defaultMaxBytes = SyncDefaults.DEFAULT_FILTER_BYTES
    private val defaultFpr = SyncDefaults.DEFAULT_FPR_PERCENT

    // Stored packets for sync:
    // - broadcast messages: up to seenCapacity() most recent for six hours, keyed by packetId
    private val messages = LinkedHashMap<String, BitchatPacket>()
    // - group messages and the latest prekey bundle per sender
    private val groupMessages = LinkedHashMap<String, BitchatPacket>()
    // - broadcast fragments and file transfers for fifteen minutes
    private val fragments = LinkedHashMap<String, BitchatPacket>()
    // - announcements: only keep latest per sender peerID
    private val latestAnnouncementByPeer = ConcurrentHashMap<String, Pair<String, BitchatPacket>>()

    private val archiveFile = context?.applicationContext?.filesDir?.let { File(it, ARCHIVE_FILE) }
    @Volatile private var restoringArchive = false

    private val responseTimesByPeer = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val observedBoardSyncPeers = ConcurrentHashMap.newKeySet<String>()

    // Snapshot & GCS payload caches, one per type scope, invalidated on any packet change
    private val stateVersion = AtomicLong(0L)
    private val snapshotCacheLock = Any()
    private val snapshotCache = HashMap<ULong, CachedSnapshot>()

    private val responseMutex = Mutex()
    private var responseJob: Job? = null
    private var periodicJob: Job? = null
    private var cleanupJob: Job? = null
    private val cleanupWakeup = Channel<Unit>(Channel.CONFLATED)

    private class CachedSnapshot(
        val version: Long,
        val expiresAtWallMs: Long,
        val cap: Int,
        val maxBytes: Int,
        val fpr: Double,
        val snapshot: SyncSnapshot,
        var payload: ByteArray? = null
    )

    private data class SyncSnapshot(
        val packets: List<Pair<String, BitchatPacket>>,
        val filter: GCSFilter.Params,
        /** Oldest covered non-announcement timestamp when the window omits older history. */
        val sinceTimestamp: ULong?
    )

    init { restoreArchive() }

    private fun invalidateSnapshotCache(clearReferences: Boolean = false) {
        stateVersion.incrementAndGet()
        if (clearReferences) {
            synchronized(snapshotCacheLock) { snapshotCache.clear() }
        }
    }

    private fun hasCachedPackets(): Boolean =
        latestAnnouncementByPeer.isNotEmpty() ||
            synchronized(messages) { messages.isNotEmpty() } ||
            synchronized(fragments) { fragments.isNotEmpty() } ||
            synchronized(groupMessages) { groupMessages.isNotEmpty() }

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

        // Demand-driven cleanup: sleeps with zero wakeups while nothing is cached.
        cleanupJob?.cancel()
        cleanupJob = scope.launch(ioDispatcher) {
            while (isActive) {
                try {
                    if (!hasCachedPackets()) {
                        cleanupWakeup.receive()
                        continue
                    }
                    delay(com.bitchat.android.util.AppConstants.Sync.CLEANUP_INTERVAL_MS)
                    pruneStaleEntries()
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
        synchronized(messages) { messages.clear() }
        synchronized(fragments) { fragments.clear() }
        synchronized(groupMessages) { groupMessages.clear() }
        latestAnnouncementByPeer.clear()
        responseTimesByPeer.clear()
        observedBoardSyncPeers.clear()
        archiveFile?.delete()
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

    private fun isBroadcast(packet: BitchatPacket): Boolean =
        packet.recipientID == null || packet.recipientID.contentEquals(SpecialRecipients.BROADCAST)

    fun onPublicPacketSeen(packet: BitchatPacket) {
        val mt = MessageType.fromValue(packet.type)
        val broadcast = isBroadcast(packet)
        val isBroadcastMessage = mt == MessageType.MESSAGE && broadcast
        val isGroupMessage = (mt == MessageType.GROUP_MESSAGE || mt == MessageType.PREKEY_BUNDLE) && broadcast
        val isFragment = (mt == MessageType.FRAGMENT || mt == MessageType.FILE_TRANSFER) && broadcast
        val isAnnouncement = mt == MessageType.ANNOUNCE
        if (!isBroadcastMessage && !isAnnouncement && !isFragment && !isGroupMessage) return

        val id = PacketIdUtil.computeIdBytes(packet).toHexString()
        val age = wallClockMs() - packet.timestamp.toLong()

        when {
            isGroupMessage -> {
                if (age !in -PUBLIC_PACKET_FUTURE_SKEW_MS..PUBLIC_MESSAGE_MAX_AGE_MS) return
                synchronized(groupMessages) {
                    // Only the latest prekey bundle per sender is useful.
                    val cacheKey = if (mt == MessageType.PREKEY_BUNDLE) "prekey-${packet.senderID.toHexString()}" else id
                    groupMessages[cacheKey] = packet
                    while (groupMessages.size > MAX_GROUP_PACKETS) {
                        val iterator = groupMessages.entries.iterator()
                        iterator.next(); iterator.remove()
                    }
                }
            }
            isBroadcastMessage -> {
                if (age !in -PUBLIC_PACKET_FUTURE_SKEW_MS..PUBLIC_MESSAGE_MAX_AGE_MS) return
                synchronized(messages) {
                    messages[id] = packet
                    // Enforce capacity (remove oldest when exceeded)
                    val cap = configProvider.seenCapacity().coerceAtLeast(1)
                    while (messages.size > cap) {
                        val it = messages.entries.iterator()
                        if (it.hasNext()) { it.next(); it.remove() } else break
                    }
                }
                if (!restoringArchive) persistArchive()
            }
            isFragment -> {
                if (age !in -PUBLIC_PACKET_FUTURE_SKEW_MS..FRAGMENT_MAX_AGE_MS) return
                synchronized(fragments) {
                    fragments[id] = packet
                    while (fragments.size > configProvider.seenCapacity().coerceAtLeast(1)) {
                        val iterator = fragments.entries.iterator()
                        if (iterator.hasNext()) { iterator.next(); iterator.remove() } else break
                    }
                }
            }
            else -> {
                // Ignore stale announcements older than STALE_PEER_TIMEOUT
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
            }
        }
        invalidateSnapshotCache()
        cleanupWakeup.trySend(Unit)
    }

    private fun peerSupportsBoard(peerID: String): Boolean =
        peerID.lowercase() in observedBoardSyncPeers ||
            latestAnnouncementByPeer[peerID.lowercase()]?.second?.payload?.let {
                com.bitchat.android.model.IdentityAnnouncement.decode(it)?.capabilities
                    ?.contains(com.bitchat.android.model.PeerCapabilities.BOARD)
            } == true

    private fun sendRequestSync() {
        PERIODIC_SCOPES.forEach { types ->
            val packet = BitchatPacket(
                type = MessageType.REQUEST_SYNC.value,
                senderID = myPeerIDBytes,
                timestamp = System.currentTimeMillis().toULong(),
                payload = buildGcsPayload(types),
                ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS // neighbors only
            )
            // Sign and broadcast
            val signed = delegate?.signPacketForBroadcast(packet) ?: packet
            delegate?.sendPacket(signed)
        }
        if (boardPacketsProvider != null) {
            latestAnnouncementByPeer.keys.filter(::peerSupportsBoard).forEach {
                sendRequestSyncToPeer(it, SyncTypeFlags.BOARD)
            }
        }
    }

    private fun sendRequestSyncToPeer(peerID: String, requestedTypes: SyncTypeFlags? = null) {
        val types = requestedTypes ?: SyncTypeFlags.PUBLIC_MESSAGES.union(SyncTypeFlags.FRAGMENTS_AND_FILES)
            .union(SyncTypeFlags.GROUP_MESSAGE).union(SyncTypeFlags.fromMessageTypes(MessageType.PREKEY_BUNDLE))
            .let { if (boardPacketsProvider != null && peerSupportsBoard(peerID)) it.union(SyncTypeFlags.BOARD) else it }
        val payload = buildGcsPayload(types)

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
        // Legacy requests without type metadata cover public messages only.
        val requestedTypes = request.types ?: SyncTypeFlags.PUBLIC_MESSAGES
        if (requestedTypes.contains(MessageType.BOARD_POST) &&
            latestAnnouncementByPeer.containsKey(fromPeerID.lowercase())
        ) {
            observedBoardSyncPeers.add(fromPeerID.lowercase())
        }
        if (!shouldRespondTo(fromPeerID)) return
        val sinceTimestamp = request.sinceTimestamp

        // Decode GCS into sorted set for membership checks
        val sorted = GCSFilter.decodeToSortedSet(request.p, request.m, request.data)
        fun mightContain(id: ByteArray): Boolean {
            val v = GCSFilter.h64(id) % request.m
            val nonZeroV = if (v == 0L) 1L else v
            return GCSFilter.contains(sorted, nonZeroV)
        }

        // The same bounded window is advertised and offered. Otherwise every request
        // incorrectly treats older packets omitted from the filter as missing forever.
        // Packets older than the requester's coverage cursor were outside its filter rather
        // than missing. Announcements are exempt: peers need signing keys to verify the rest.
        if (!responseMutex.tryLock()) return
        responseJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val missing = buildSyncSnapshot(requestedTypes).packets
                    .filter { (_, packet) ->
                        packet.type == MessageType.ANNOUNCE.value ||
                            sinceTimestamp == null ||
                            packet.timestamp >= sinceTimestamp
                    }
                    .filter { (id, _) -> !mightContain(hexToBytes(id)) }
                    .sortedWith(compareBy<Pair<String, BitchatPacket>> {
                        if (it.second.type == MessageType.ANNOUNCE.value) 0 else 1
                    }.thenBy { it.second.timestamp }.thenBy { it.first })
                missing.forEachIndexed { index, (_, packet) ->
                    if (index > 0) delay(RESPONSE_PACING_MS)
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

    /** Bounds per-peer responses to MAX_RESPONSES_PER_WINDOW per 30 s and tracked peers to 256. */
    private fun shouldRespondTo(peerID: String): Boolean {
        val now = monotonicClockMs()
        responseTimesByPeer.entries.removeIf { (_, times) ->
            synchronized(times) { times.isEmpty() || now - times.last() >= RESPONSE_WINDOW_MS }
        }
        if (responseTimesByPeer.size >= MAX_RATE_TRACKED_PEERS && !responseTimesByPeer.containsKey(peerID)) return false
        val times = responseTimesByPeer.computeIfAbsent(peerID) { ArrayDeque() }
        return synchronized(times) {
            while (times.isNotEmpty() && now - times.first() >= RESPONSE_WINDOW_MS) {
                times.removeFirst()
            }
            if (times.size >= MAX_RESPONSES_PER_WINDOW) {
                false
            } else {
                times.addLast(now)
                true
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

    private fun groupCandidates(types: SyncTypeFlags): List<Pair<String, BitchatPacket>> = synchronized(groupMessages) {
        val now = wallClockMs()
        groupMessages.entries.removeAll { now - it.value.timestamp.toLong() > PUBLIC_MESSAGE_MAX_AGE_MS }
        groupMessages.values
            .filter { packet -> MessageType.fromValue(packet.type)?.let(types::contains) == true }
            .map { packet -> PacketIdUtil.computeIdBytes(packet).toHexString() to packet }
    }

    private fun buildSyncSnapshot(types: SyncTypeFlags = SyncTypeFlags.PUBLIC_MESSAGES): SyncSnapshot {
        val maxBytes = try { configProvider.gcsMaxBytes() } catch (_: Exception) { defaultMaxBytes }
        val fpr = try { configProvider.gcsTargetFpr() } catch (_: Exception) { defaultFpr }
        val cap = configProvider.seenCapacity().coerceAtLeast(1)
        val now = wallClockMs()
        val version = stateVersion.get()
        // Board posts come from an external provider whose changes this manager cannot observe.
        val cacheable = !types.contains(MessageType.BOARD_POST)

        if (cacheable) {
            synchronized(snapshotCacheLock) {
                val existing = snapshotCache[types.rawValue]
                if (existing != null &&
                    existing.version == version &&
                    now <= existing.expiresAtWallMs &&
                    existing.cap == cap &&
                    existing.maxBytes == maxBytes &&
                    existing.fpr == fpr
                ) {
                    return existing.snapshot
                }
            }
        }

        val maxAnnouncementAgeMs = com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS
        var earliestExpiryWallMs = Long.MAX_VALUE
        val announcements = HashMap<String, Pair<String, BitchatPacket>>()
        if (types.contains(MessageType.ANNOUNCE)) {
            for ((peer, pair) in latestAnnouncementByPeer.entries) {
                val ts = pair.second.timestamp.toLong()
                if (now - ts <= maxAnnouncementAgeMs) {
                    announcements[peer] = pair
                    val expiresAt = ts + maxAnnouncementAgeMs
                    if (expiresAt < earliestExpiryWallMs) {
                        earliestExpiryWallMs = expiresAt
                    }
                }
            }
        }
        val candidates = announcements.values.toMutableList()
        if (types.contains(MessageType.MESSAGE)) {
            synchronized(messages) {
                candidates.addAll(messages.entries.map { it.key to it.value })
            }
        }
        synchronized(fragments) {
            fragments.entries
                .filter { MessageType.fromValue(it.value.type)?.let(types::contains) == true }
                .mapTo(candidates) { it.key to it.value }
        }
        if (types.contains(MessageType.GROUP_MESSAGE) || types.contains(MessageType.PREKEY_BUNDLE)) {
            candidates.addAll(groupCandidates(types))
        }
        if (types.contains(MessageType.BOARD_POST)) {
            boardPacketsProvider?.invoke().orEmpty().take(MAX_BOARD_PACKETS).mapTo(candidates) { packet ->
                PacketIdUtil.computeIdBytes(packet).toHexString() to packet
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
        val encodedCount = filter.includedCount.coerceIn(0, selected.size)
        val covered = selected.take(encodedCount)
        // When older history did not fit, advertise a coverage cursor so the responder does
        // not treat that omitted tail as missing. Announcements are exempt from the cursor.
        val sinceTimestamp = if (encodedCount < candidates.size) {
            covered.asSequence()
                .filter { it.second.type != MessageType.ANNOUNCE.value }
                .minOfOrNull { it.second.timestamp }
        } else null
        val snapshot = SyncSnapshot(covered, filter, sinceTimestamp)

        if (cacheable) {
            synchronized(snapshotCacheLock) {
                if (stateVersion.get() == version) {
                    snapshotCache[types.rawValue] = CachedSnapshot(
                        version = version,
                        expiresAtWallMs = earliestExpiryWallMs,
                        cap = cap,
                        maxBytes = maxBytes,
                        fpr = fpr,
                        snapshot = snapshot
                    )
                }
            }
        }
        return snapshot
    }

    /** Legacy public-message payload; kept for callers and tests that predate typed sync. */
    private fun buildGcsPayload(): ByteArray = buildGcsPayload(SyncTypeFlags.PUBLIC_MESSAGES)

    internal fun buildGcsPayload(types: SyncTypeFlags): ByteArray {
        val snapshot = buildSyncSnapshot(types)
        synchronized(snapshotCacheLock) {
            val cached = snapshotCache[types.rawValue]
            if (cached?.snapshot === snapshot) {
                cached.payload?.let { return it }
            }
        }
        val params = snapshot.filter
        val encoded = RequestSyncPacket(
            p = params.p,
            m = params.m.coerceAtLeast(1),
            data = params.data,
            types = types,
            sinceTimestamp = snapshot.sinceTimestamp
        ).encode()
        synchronized(snapshotCacheLock) {
            val cached = snapshotCache[types.rawValue]
            if (cached?.snapshot === snapshot) {
                cached.payload = encoded
            }
        }
        return encoded
    }

    // Announcements age out quickly; public history remains independently sync-able for six hours.
    private fun pruneStaleEntries() {
        val now = wallClockMs()
        val stalePeers = latestAnnouncementByPeer.entries
            .filter { (_, pair) -> now - pair.second.timestamp.toLong() > com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS }
            .map { it.key }

        var changed = false
        for (peerID in stalePeers) {
            changed = latestAnnouncementByPeer.remove(peerID) != null || changed
        }
        val messagesPruned = synchronized(messages) {
            messages.entries.removeAll { now - it.value.timestamp.toLong() > PUBLIC_MESSAGE_MAX_AGE_MS }
        }
        changed = messagesPruned || changed
        synchronized(fragments) {
            changed = fragments.entries.removeAll { now - it.value.timestamp.toLong() > FRAGMENT_MAX_AGE_MS } || changed
        }
        synchronized(groupMessages) {
            changed = groupMessages.entries.removeAll { now - it.value.timestamp.toLong() > PUBLIC_MESSAGE_MAX_AGE_MS } || changed
        }
        if (changed) invalidateSnapshotCache()
        if (messagesPruned) persistArchive()
        if (stalePeers.isNotEmpty()) Log.d(TAG, "Pruned ${stalePeers.size} stale announcements")
    }

    // Explicitly remove stored announcement for a given peer (hex ID). Public messages stay
    // sync-able for their six-hour window, matching iOS public history.
    fun removeAnnouncementForPeer(peerID: String) {
        val key = peerID.lowercase()
        if (latestAnnouncementByPeer.remove(key) != null) {
            invalidateSnapshotCache()
            Log.d(TAG, "Removed stored announcement for peer $peerID")
        }
    }

    private fun restoreArchive() {
        val file = archiveFile ?: return
        if (!file.exists()) return
        try {
            restoringArchive = true
            java.io.DataInputStream(file.inputStream().buffered()).use { input ->
                val count = input.readInt()
                require(count in 0..configProvider.seenCapacity())
                repeat(count) {
                    val length = input.readInt()
                    require(length in 1..(com.bitchat.android.util.AppConstants.Protocol.MAX_PAYLOAD_LENGTH + 256))
                    val bytes = ByteArray(length)
                    input.readFully(bytes)
                    val packet = com.bitchat.android.protocol.BinaryProtocol.decode(bytes) ?: return@repeat
                    onPublicPacketSeen(packet)
                }
            }
        } catch (_: Exception) {
            synchronized(messages) { messages.clear() }
            invalidateSnapshotCache()
        } finally {
            restoringArchive = false
        }
    }

    @Synchronized
    private fun persistArchive() {
        val file = archiveFile ?: return
        try {
            val packets = synchronized(messages) { messages.values.toList() }
            val temporary = File(file.parentFile, "${file.name}.tmp")
            java.io.DataOutputStream(temporary.outputStream().buffered()).use { output ->
                output.writeInt(packets.size)
                packets.forEach { packet ->
                    val encoded = com.bitchat.android.protocol.BinaryProtocol.encode(packet, padding = false) ?: return@forEach
                    output.writeInt(encoded.size)
                    output.write(encoded)
                }
            }
            try {
                java.nio.file.Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Exception) {
                // Some Android filesystems do not support ATOMIC_MOVE. Preserve the durable
                // public-history guarantee with a regular replacement move before giving up.
                try {
                    java.nio.file.Files.move(
                        temporary.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: Exception) {
                    temporary.delete()
                }
            }
        } catch (_: Exception) { }
    }
}
