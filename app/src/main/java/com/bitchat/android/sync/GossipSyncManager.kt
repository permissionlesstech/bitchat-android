package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.GroupMessagePacketPolicy
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.hexNibbleOrNegative
import com.bitchat.android.util.toHexString
import kotlin.math.floor
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Gossip-based synchronization manager using on-demand GCS filters.
 *
 * Tracks seen public packets across type- and time-bounded stores:
 * - ANNOUNCE: latest per peer within STALE_PEER_TIMEOUT_MS
 * - Broadcast MESSAGE: up to 6 hours (with 2-minute future-skew tolerance), optionally archived
 * - Broadcast GROUP_MESSAGE: up to 6 hours (GroupMessagePacketPolicy)
 * - Broadcast FRAGMENT / FILE_TRANSFER: up to 15 minutes (with 2-minute future-skew tolerance)
 *
 * Sends type-scoped sync rounds (primary round for ANNOUNCE + MESSAGE + GROUP_MESSAGE; separate
 * round for FRAGMENT + FILE_TRANSFER) and emits TLV 0x05 `sinceTimestamp` whenever the GCS filter
 * could not cover all fresh non-announce candidates.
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
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val archive: GossipMessageArchive? = null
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
        const val PUBLIC_MESSAGE_MAX_AGE_MS: Long = BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS
        const val SHORT_PACKET_MAX_AGE_MS: Long = BroadcastPacketPolicy.SHORT_PACKET_MAX_AGE_MS
        const val PUBLIC_PACKET_FUTURE_SKEW_MS: Long = BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS

        const val GROUP_MESSAGE_CAPACITY: Int = 200
        const val GROUP_MESSAGE_MAX_BYTES: Int = 4 * 1024 * 1024
        const val FRAGMENT_CAPACITY: Int = 600
        const val FRAGMENT_MAX_BYTES: Int = 4 * 1024 * 1024
        const val FILE_TRANSFER_CAPACITY: Int = 200
        const val FILE_TRANSFER_MAX_BYTES: Int = 4 * 1024 * 1024

        private const val MAX_PENDING_SYNC_RESPONSES: Int = 32
        private const val MEDIA_SYNC_EVERY_N_ROUNDS: Int = 3

        val PRIMARY_SYNC_TYPES: SyncTypeFlags =
            SyncTypeFlags.PUBLIC_MESSAGES.union(SyncTypeFlags.GROUP_MESSAGE)
        val MEDIA_SYNC_TYPES: SyncTypeFlags = SyncTypeFlags.FRAGMENTS_AND_FILES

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
    // - broadcast messages: keep up to seenCapacity() most recent within 6 hours, keyed by packetId
    private val messages = LinkedHashMap<String, BitchatPacket>()
    // - private-group ciphertext: relayed without membership, bounded by count + bytes + 6 hours
    private val groupMessages = LinkedHashMap<String, BitchatPacket>()
    // - broadcast fragments: bounded by 600 entries + 4 MiB + 15 minutes
    private val fragments = LinkedHashMap<String, BitchatPacket>()
    // - broadcast file transfers: bounded by 200 entries + 4 MiB + 15 minutes
    private val fileTransfers = LinkedHashMap<String, BitchatPacket>()
    // - announcements: only keep latest per sender peerID within STALE_PEER_TIMEOUT_MS
    private val latestAnnouncementByPeer = ConcurrentHashMap<String, Pair<String, BitchatPacket>>()

    /**
     * Per-requester token buckets. `requestTokens` bounds how often we decode a peer's filter.
     * `responseTokens` bounds how many packets that peer can pull. Both refill with elapsed time.
     * Keyed only by the transport's ingress link. REQUEST_SYNC is unauthenticated,
     * so a sender id on the wire is free to rotate and is never a budget key.
     */
    private class RequesterBudget(
        var requestTokens: Double,
        var responseTokens: Double,
        var lastRefillMs: Long
    )

    private val requesterBudgets =
        object : LinkedHashMap<String, RequesterBudget>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, RequesterBudget>
            ): Boolean = size > AppConstants.Sync.MAX_TRACKED_REQUESTERS
        }

    // Archive coordination: all file I/O (startup restore, saves, and wipes) runs serialized off
    // the caller/main thread on a SupervisorJob-backed single-threaded IO dispatcher so stop()
    // flushes survive serviceScope teardown. Operations are enqueued onto archiveOpQueue inside
    // synchronized(messages) in exact revision order, optional cross-instance prerequisites
    // complete asynchronously before any I/O runs, and every generation/revision check + save/wipe
    // executes atomically under archiveIoLock.
    private sealed class ArchiveOp(val generation: Long, val revision: Long) {
        class Restore(generation: Long, val clearEpoch: Long) : ArchiveOp(generation, 0L)

        sealed class Write(generation: Long, revision: Long) : ArchiveOp(generation, revision)

        class Save(generation: Long, revision: Long, val snapshot: List<BitchatPacket>) :
            Write(generation, revision)

        class Wipe(generation: Long, revision: Long) : Write(generation, revision)
    }

    private enum class ArchiveWriteOutcome { WRITTEN, STALE, FAILED }

    private val archiveRestored = AtomicBoolean(false)
    private var archiveRestoredComplete: Boolean = (archive == null)
    private val excludedRestoreSenders = HashSet<String>()
    private val archiveGeneration = AtomicLong(0L)
    private var inMemoryClearEpoch: Long = 0L
    private var archiveRevision: Long = 0L
    private var archiveScheduledRevision: Long = 0L
    private var archivePersistedRevision: Long = 0L
    private var archivePendingWipe: Boolean = false
    private val archiveOpQueue = ArrayDeque<ArchiveOp>()
    private var archiveDrainJob: Job? = null
    private val archivePrerequisiteLock = Any()
    private var archivePrerequisite: (suspend () -> Unit)? = null
    private var archivePrerequisiteInFlight: CompletableDeferred<Unit>? = null
    @OptIn(ExperimentalCoroutinesApi::class)
    private val archiveIoScope = CoroutineScope(SupervisorJob() + ioDispatcher.limitedParallelism(1))
    private val archiveIoLock = Any()
    private var archiveLastWrittenGeneration: Long = -1L
    private var archiveLastWrittenRevision: Long = 0L

    // Snapshot & GCS payload cache per SyncTypeFlags, invalidated on any packet/config change
    private data class CachedSnapshot(
        val version: Long,
        val expiresAtWallMs: Long,
        val cap: Int,
        val maxBytes: Int,
        val fpr: Double,
        val snapshot: SyncSnapshot,
        var gcsPayload: ByteArray? = null
    )

    private val stateVersion = AtomicLong(0L)
    private val snapshotCacheLock = Any()
    private val snapshotCache = HashMap<SyncTypeFlags, CachedSnapshot>()

    private data class PendingSyncResponse(
        val peerID: String,
        val budgetKey: String,
        val requestedTypes: SyncTypeFlags,
        val request: RequestSyncPacket
    )

    private val pendingSyncResponses =
        LinkedHashMap<Triple<String, String, SyncTypeFlags>, PendingSyncResponse>()
    private var responseJob: Job? = null
    private var periodicJob: Job? = null
    private var cleanupJob: Job? = null
    private val cleanupWakeup = Channel<Unit>(Channel.CONFLATED)

    private fun invalidateSnapshotCache(clearReferences: Boolean = false) {
        stateVersion.incrementAndGet()
        if (clearReferences) {
            synchronized(snapshotCacheLock) {
                snapshotCache.clear()
            }
        }
    }

    fun start() {
        launchArchiveRestoreIfNeeded()

        periodicJob?.cancel()
        var lastTickMonoMs = monotonicClockMs()
        var periodicRoundCount = 0
        periodicJob = scope.launch(ioDispatcher) {
            val intervalFlow = syncIntervalFlow
            if (intervalFlow != null) {
                var firstEmission = true
                intervalFlow.distinctUntilChanged().collectLatest { rawIntervalMs ->
                    if (!firstEmission) {
                        // Flush dirty archive when power/background profile transitions.
                        persistArchiveIfDirty()
                    }
                    firstEmission = false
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
                                periodicRoundCount++
                                sendPeriodicSyncRounds(periodicRoundCount)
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
                            periodicRoundCount++
                            sendPeriodicSyncRounds(periodicRoundCount)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { Log.e(TAG, "Periodic sync error: ${e.message}") }
                }
            }
        }

        // Demand-driven maintenance: sleeps with zero wakeups while all stores are empty & clean.
        cleanupJob?.cancel()
        cleanupJob = scope.launch(ioDispatcher) {
            while (isActive) {
                try {
                    if (isMaintenanceIdle()) {
                        cleanupWakeup.receive()
                        continue
                    }
                    delay(AppConstants.Sync.CLEANUP_INTERVAL_MS)
                    pruneStaleAnnouncements()
                    pruneExpiredPackets()
                    persistArchiveIfDirty()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.e(TAG, "Periodic cleanup error: ${e.message}") }
            }
        }
    }

    @Synchronized
    fun stop() {
        persistNow()
        synchronized(pendingSyncResponses) {
            pendingSyncResponses.clear()
            responseJob?.cancel()
            responseJob = null
        }
        periodicJob?.cancel(); periodicJob = null
        cleanupJob?.cancel(); cleanupJob = null
    }

    @Synchronized
    fun clear(wipeArchive: Boolean = false) {
        synchronized(pendingSyncResponses) {
            pendingSyncResponses.clear()
            responseJob?.cancel()
            responseJob = null
        }
        val wipeJob = synchronized(messages) {
            messages.clear()
            if (wipeArchive) {
                val wipeGen = archiveGeneration.incrementAndGet()
                archiveRestored.set(true)
                archiveRestoredComplete = true
                excludedRestoreSenders.clear()
                val nextRev = ++archiveRevision
                if (archive != null) {
                    archiveScheduledRevision = nextRev
                    archivePendingWipe = true
                    scheduleArchiveOpLocked(ArchiveOp.Wipe(wipeGen, nextRev))
                } else {
                    archiveScheduledRevision = nextRev
                    archivePersistedRevision = nextRev
                    archivePendingWipe = false
                    null
                }
            } else {
                inMemoryClearEpoch++
                val currentGen = archiveGeneration.get()
                val hasPendingSaveForCurrentGen = archiveOpQueue.any {
                    it is ArchiveOp.Save && it.generation == currentGen
                }
                if (!hasPendingSaveForCurrentGen) {
                    if (archiveOpQueue.removeAll { it is ArchiveOp.Restore }) {
                        archiveRestored.set(false)
                    }
                }
                if (!archivePendingWipe) {
                    val nextRev = ++archiveRevision
                    archiveScheduledRevision = nextRev
                    archivePersistedRevision = nextRev
                }
                null
            }
        }
        synchronized(groupMessages) { groupMessages.clear() }
        synchronized(fragments) { fragments.clear() }
        synchronized(fileTransfers) { fileTransfers.clear() }
        latestAnnouncementByPeer.clear()
        synchronized(requesterBudgets) {
            requesterBudgets.clear()
        }
        invalidateSnapshotCache(clearReferences = true)
        if (wipeJob != null) {
            cleanupWakeup.trySend(Unit)
            wipeJob.start()
        }
        Log.d(TAG, "Cleared gossip sync caches (wipeArchive=$wipeArchive)")
    }

    /**
     * Registers an asynchronous prerequisite (such as a retiring manager's [awaitArchiveIdle])
     * that must complete before this manager performs any archive restore, save, or wipe I/O.
     */
    internal fun setArchivePrerequisite(prerequisite: suspend () -> Unit) {
        synchronized(archivePrerequisiteLock) {
            val existing = archivePrerequisite
            archivePrerequisite = if (existing == null) {
                prerequisite
            } else {
                {
                    existing()
                    prerequisite()
                }
            }
        }
    }

    /** Schedules an off-main-thread flush of the dirty public message archive (e.g. on stop/background). */
    fun persistNow(): Job? {
        if (archive == null) return null
        val job = synchronized(messages) {
            if (archiveRevision <= archiveScheduledRevision) return null
            val gen = archiveGeneration.get()
            val rev = archiveRevision
            archiveScheduledRevision = rev
            val op = if (archivePendingWipe) {
                ArchiveOp.Wipe(gen, rev)
            } else {
                ArchiveOp.Save(
                    gen,
                    rev,
                    messages.values.filter { it.signature?.isNotEmpty() == true }
                )
            }
            scheduleArchiveOpLocked(op)
        }
        job.start()
        return job
    }

    /** Suspends until all previously queued archive restore/save/wipe tasks have completed on [archiveIoScope]. */
    suspend fun awaitArchiveIdle() {
        while (true) {
            val pending = synchronized(messages) { archiveDrainJob }
            if (pending != null) {
                pending.start()
                pending.join()
                continue
            }
            val done = CompletableDeferred<Unit>()
            archiveIoScope.launch {
                try {
                    awaitArchivePrerequisite()
                } finally {
                    done.complete(Unit)
                }
            }
            done.await()
            if (synchronized(messages) { archiveOpQueue.isEmpty() && archiveDrainJob == null }) {
                return
            }
        }
    }

    fun scheduleInitialSync(delayMs: Long = 5_000L) {
        scope.launch(ioDispatcher) {
            delay(delayMs)
            if (hasPeersProvider()) {
                sendRequestSync(PRIMARY_SYNC_TYPES)
            }
        }
    }

    fun scheduleInitialSyncToPeer(peerID: String, delayMs: Long = 5_000L) {
        scope.launch(ioDispatcher) {
            delay(delayMs)
            sendRequestSyncToPeer(peerID, PRIMARY_SYNC_TYPES)
        }
    }

    fun onPublicPacketSeen(packet: BitchatPacket) {
        val mt = MessageType.fromValue(packet.type) ?: return
        val isBroadcast = BroadcastPacketPolicy.isBroadcast(packet)
        val isAnnouncement = mt == MessageType.ANNOUNCE
        val isBroadcastMessage = mt == MessageType.MESSAGE && isBroadcast
        val isGroupMessage = mt == MessageType.GROUP_MESSAGE && isBroadcast
        val isBroadcastFragment = mt == MessageType.FRAGMENT && isBroadcast
        val isBroadcastFile = mt == MessageType.FILE_TRANSFER && isBroadcast
        if (!isAnnouncement && !isBroadcastMessage && !isGroupMessage && !isBroadcastFragment && !isBroadcastFile) {
            return
        }

        val now = wallClockMs()
        when {
            isGroupMessage -> {
                if (!GroupMessagePacketPolicy.isFresh(packet, now)) return
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                synchronized(groupMessages) {
                    groupMessages[id] = packet
                    trimMapByCountAndBytesLocked(groupMessages, GROUP_MESSAGE_CAPACITY, GROUP_MESSAGE_MAX_BYTES)
                }
                invalidateSnapshotCache()
                cleanupWakeup.trySend(Unit)
            }
            isBroadcastMessage -> {
                if (!BroadcastPacketPolicy.isFreshBroadcast(packet, now)) return
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                val cap = configProvider.seenCapacity().coerceAtLeast(1)
                synchronized(messages) {
                    messages[id] = packet
                    trimMapByCountLocked(messages, cap)
                    if (archive != null && packet.signature?.isNotEmpty() == true) {
                        archiveRevision++
                        archivePendingWipe = false
                    }
                }
                invalidateSnapshotCache()
                cleanupWakeup.trySend(Unit)
            }
            isBroadcastFragment -> {
                if (!BroadcastPacketPolicy.isFreshBroadcast(packet, now)) return
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                synchronized(fragments) {
                    fragments[id] = packet
                    trimMapByCountAndBytesLocked(fragments, FRAGMENT_CAPACITY, FRAGMENT_MAX_BYTES)
                }
                invalidateSnapshotCache()
                cleanupWakeup.trySend(Unit)
            }
            isBroadcastFile -> {
                if (!BroadcastPacketPolicy.isFreshBroadcast(packet, now)) return
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                synchronized(fileTransfers) {
                    fileTransfers[id] = packet
                    trimMapByCountAndBytesLocked(fileTransfers, FILE_TRANSFER_CAPACITY, FILE_TRANSFER_MAX_BYTES)
                }
                invalidateSnapshotCache()
                cleanupWakeup.trySend(Unit)
            }
            isAnnouncement -> {
                val age = now - packet.timestamp.toLong()
                if (age > AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                    Log.d(TAG, "Ignoring stale ANNOUNCE (age=${age}ms > ${AppConstants.Mesh.STALE_PEER_TIMEOUT_MS}ms)")
                    return
                }
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                val sender = packet.senderID.toHexString()
                latestAnnouncementByPeer[sender] = id to packet
                val cap = configProvider.seenCapacity().coerceAtLeast(1)
                while (latestAnnouncementByPeer.size > cap) {
                    val it = latestAnnouncementByPeer.entries.iterator()
                    if (it.hasNext()) { it.next(); it.remove() } else break
                }
                invalidateSnapshotCache()
                cleanupWakeup.trySend(Unit)
            }
        }
    }

    private fun sendPeriodicSyncRounds(roundNumber: Int) {
        sendRequestSync(PRIMARY_SYNC_TYPES)
        if (hasFreshMediaCandidates() || roundNumber % MEDIA_SYNC_EVERY_N_ROUNDS == 0) {
            sendRequestSync(MEDIA_SYNC_TYPES)
        }
    }

    private fun hasFreshMediaCandidates(): Boolean {
        val now = wallClockMs()
        val hasFrag = synchronized(fragments) {
            fragments.values.any { BroadcastPacketPolicy.isFreshBroadcast(it, now) }
        }
        if (hasFrag) return true
        return synchronized(fileTransfers) {
            fileTransfers.values.any { BroadcastPacketPolicy.isFreshBroadcast(it, now) }
        }
    }

    private fun sendRequestSync(types: SyncTypeFlags = PRIMARY_SYNC_TYPES) {
        val payload = buildGcsPayload(types)
        val packet = BitchatPacket(
            type = MessageType.REQUEST_SYNC.value,
            senderID = myPeerIDBytes,
            timestamp = wallClockMs().toULong(),
            payload = payload,
            ttl = AppConstants.SYNC_TTL_HOPS // neighbors only
        )
        val signed = delegate?.signPacketForBroadcast(packet) ?: packet
        delegate?.sendPacket(signed)
    }

    private fun sendRequestSyncToPeer(peerID: String, types: SyncTypeFlags = PRIMARY_SYNC_TYPES) {
        val payload = buildGcsPayload(types)
        val packet = BitchatPacket(
            type = MessageType.REQUEST_SYNC.value,
            senderID = myPeerIDBytes,
            recipientID = MeshPacketUtils.hexStringToByteArray(peerID),
            timestamp = wallClockMs().toULong(),
            payload = payload,
            ttl = AppConstants.SYNC_TTL_HOPS // neighbor only
        )
        Log.d(TAG, "Sending sync request to $peerID (${payload.size} bytes)")
        val signed = delegate?.signPacketForBroadcast(packet) ?: packet
        delegate?.sendPacketToPeer(peerID, signed)
    }

    private fun capacityDouble(): Double = try {
        configProvider.seenCapacity()
    } catch (_: Exception) {
        0
    }.coerceAtLeast(1).toDouble()

    private fun refillBudgetLocked(budget: RequesterBudget, capacity: Double, now: Long) {
        val elapsedMs = (now - budget.lastRefillMs).coerceAtLeast(0L).toDouble()
        budget.lastRefillMs = now
        budget.requestTokens = (
            budget.requestTokens + elapsedMs / AppConstants.Sync.REQUEST_INTERVAL_MS
            ).coerceAtMost(AppConstants.Sync.REQUEST_BURST.toDouble())
        budget.responseTokens = (
            budget.responseTokens +
                capacity * elapsedMs / AppConstants.Sync.RESPONSE_REFILL_WINDOW_MS
            ).coerceAtMost(capacity)
    }

    /**
     * Charges [budgetKey] for one request and returns true when admitted, or false when the
     * request must be dropped. Called before any decoding or hashing.
     */
    private fun admitRequest(budgetKey: String): Boolean {
        val capacity = capacityDouble()
        val now = monotonicClockMs()

        synchronized(requesterBudgets) {
            val budget = requesterBudgets.getOrPut(budgetKey) {
                RequesterBudget(
                    requestTokens = AppConstants.Sync.REQUEST_BURST.toDouble(),
                    responseTokens = capacity,
                    lastRefillMs = now
                )
            }
            refillBudgetLocked(budget, capacity, now)

            if (budget.requestTokens < 1.0) return false
            if (floor(budget.responseTokens).toInt() <= 0) return false

            budget.requestTokens -= 1.0
            return true
        }
    }

    private fun currentResponseAllowance(budgetKey: String): Int {
        val capacity = capacityDouble()
        val now = monotonicClockMs()

        synchronized(requesterBudgets) {
            val budget = requesterBudgets[budgetKey] ?: return 0
            refillBudgetLocked(budget, capacity, now)
            return floor(budget.responseTokens).toInt().coerceAtLeast(0)
        }
    }

    internal fun trackedRequesterCount(): Int = synchronized(requesterBudgets) {
        requesterBudgets.size
    }

    private fun chargeResponses(budgetKey: String, sent: Int) {
        if (sent <= 0) return
        synchronized(requesterBudgets) {
            val budget = requesterBudgets[budgetKey] ?: return
            budget.responseTokens = (budget.responseTokens - sent).coerceAtLeast(0.0)
        }
    }

    /**
     * @param ingressLinkID locally-assigned identity of the link the request arrived on. The
     *   sender id is unauthenticated, so budgeting by it would let a peer mint a fresh allowance
     *   per request.
     */
    fun handleRequestSync(
        fromPeerID: String,
        request: RequestSyncPacket,
        ingressLinkID: String? = null
    ) {
        val budgetKey = ingressLinkID
        if (budgetKey == null) {
            Log.d(TAG, "Dropping REQUEST_SYNC from ${fromPeerID.take(8)}: no ingress link")
            return
        }
        if (!admitRequest(budgetKey)) {
            Log.d(TAG, "Dropping REQUEST_SYNC from ${fromPeerID.take(8)}: over budget")
            return
        }

        // Peers that predate typed requests only understand public messages.
        val requestedTypes = request.types ?: SyncTypeFlags.PUBLIC_MESSAGES
        val queueKey = Triple(budgetKey, fromPeerID.lowercase(), requestedTypes)

        synchronized(pendingSyncResponses) {
            pendingSyncResponses[queueKey] = PendingSyncResponse(
                peerID = fromPeerID,
                budgetKey = budgetKey,
                requestedTypes = requestedTypes,
                request = request
            )
            while (pendingSyncResponses.size > MAX_PENDING_SYNC_RESPONSES) {
                val oldest = pendingSyncResponses.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                } else {
                    break
                }
            }
            if (responseJob == null || responseJob?.isActive != true) {
                responseJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    drainSyncResponses()
                }
            }
        }
    }

    private suspend fun drainSyncResponses() {
        while (true) {
            val next = synchronized(pendingSyncResponses) {
                val it = pendingSyncResponses.entries.iterator()
                if (!it.hasNext()) {
                    responseJob = null
                    return
                }
                val item = it.next().value
                it.remove()
                item
            }

            val allowance = currentResponseAllowance(next.budgetKey)
            if (allowance <= 0) {
                continue
            }

            // Decode GCS into sorted set for membership checks
            val sorted = GCSFilter.decodeToSortedSet(next.request.p, next.request.m, next.request.data)
            fun mightContain(id: ByteArray): Boolean {
                val v = GCSFilter.h64(id) % next.request.m
                val nonZeroV = if (v == 0L) 1L else v
                return GCSFilter.contains(sorted, nonZeroV)
            }

            var sent = 0
            try {
                val since = next.request.sinceTimestamp
                val missing = buildSyncSnapshot(next.requestedTypes).packets
                    .filter { (id, packet) ->
                        // Enforce sinceTimestamp for non-announce packets; keep fresh ANNOUNCE
                        // packets exempt so signing keys are always delivered.
                        if (since != null &&
                            packet.type != MessageType.ANNOUNCE.value &&
                            packet.timestamp < since
                        ) {
                            return@filter false
                        }
                        !mightContain(hexToBytes(id))
                    }
                    .sortedWith(compareBy<Pair<String, BitchatPacket>> {
                        if (it.second.type == MessageType.ANNOUNCE.value) 0 else 1
                    }.thenBy { it.second.timestamp }.thenBy { it.first })
                    .take(allowance)
                missing.forEachIndexed { index, (_, packet) ->
                    if (index > 0) delay(20L)
                    currentCoroutineContext().ensureActive()
                    delegate?.sendPacketToPeer(
                        next.peerID,
                        packet.copy(ttl = AppConstants.SYNC_TTL_HOPS)
                    )
                    sent++
                }
            } finally {
                chargeResponses(next.budgetKey, sent)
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
        val filter: GCSFilter.Params,
        val sinceTimestamp: ULong?
    )

    private fun buildSyncSnapshot(types: SyncTypeFlags): SyncSnapshot {
        val maxBytes = try { configProvider.gcsMaxBytes() } catch (_: Exception) { defaultMaxBytes }
        val fpr = try { configProvider.gcsTargetFpr() } catch (_: Exception) { defaultFpr }
        val configuredCap = configProvider.seenCapacity().coerceAtLeast(1)
        val cap = if (types == MEDIA_SYNC_TYPES) {
            maxOf(configuredCap, FRAGMENT_CAPACITY + FILE_TRANSFER_CAPACITY)
        } else {
            configuredCap
        }
        val now = wallClockMs()
        val version = stateVersion.get()

        synchronized(snapshotCacheLock) {
            val existing = snapshotCache[types]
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

        val maxAnnouncementAgeMs = AppConstants.Mesh.STALE_PEER_TIMEOUT_MS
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
                val removed = messages.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }
                if (removed && archive != null) {
                    archiveRevision++
                }
                for ((id, packet) in messages) {
                    candidates.add(id to packet)
                    BroadcastPacketPolicy.expiresAtMs(packet)?.let {
                        earliestExpiryWallMs = minOf(earliestExpiryWallMs, it)
                    }
                }
            }
        }
        if (types.contains(MessageType.GROUP_MESSAGE)) {
            synchronized(groupMessages) {
                groupMessages.values.removeAll { !GroupMessagePacketPolicy.isFresh(it, now) }
                for ((id, packet) in groupMessages) {
                    candidates.add(id to packet)
                    earliestExpiryWallMs =
                        minOf(earliestExpiryWallMs, GroupMessagePacketPolicy.expiresAtMs(packet))
                }
            }
        }
        if (types.contains(MessageType.FRAGMENT)) {
            synchronized(fragments) {
                fragments.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }
                for ((id, packet) in fragments) {
                    candidates.add(id to packet)
                    BroadcastPacketPolicy.expiresAtMs(packet)?.let {
                        earliestExpiryWallMs = minOf(earliestExpiryWallMs, it)
                    }
                }
            }
        }
        if (types.contains(MessageType.FILE_TRANSFER)) {
            synchronized(fileTransfers) {
                fileTransfers.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }
                for ((id, packet) in fileTransfers) {
                    candidates.add(id to packet)
                    BroadcastPacketPolicy.expiresAtMs(packet)?.let {
                        earliestExpiryWallMs = minOf(earliestExpiryWallMs, it)
                    }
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
            val announcement = if (packet.type == MessageType.MESSAGE.value && types.contains(MessageType.ANNOUNCE)) {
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
        val included = selected.take(encodedCount)

        val totalNonAnnounce = candidates.count { it.second.type != MessageType.ANNOUNCE.value }
        val includedNonAnnounce = included.filter { it.second.type != MessageType.ANNOUNCE.value }
        val sinceTimestamp = if (includedNonAnnounce.size < totalNonAnnounce) {
            includedNonAnnounce.minOfOrNull { it.second.timestamp }
        } else {
            null
        }

        val snapshot = SyncSnapshot(included, filter, sinceTimestamp)

        synchronized(snapshotCacheLock) {
            if (stateVersion.get() == version) {
                snapshotCache[types] = CachedSnapshot(
                    version = version,
                    expiresAtWallMs = earliestExpiryWallMs,
                    cap = cap,
                    maxBytes = maxBytes,
                    fpr = fpr,
                    snapshot = snapshot
                )
            }
        }
        return snapshot
    }

    // Kept with zero arguments for reflection-based tests (e.g. GossipSyncLoadTest).
    private fun buildGcsPayload(): ByteArray = buildGcsPayload(PRIMARY_SYNC_TYPES)

    internal fun buildGcsPayload(types: SyncTypeFlags): ByteArray {
        val snapshot = buildSyncSnapshot(types)
        synchronized(snapshotCacheLock) {
            val cached = snapshotCache[types]
            if (cached != null && cached.snapshot === snapshot) {
                cached.gcsPayload?.let { return it }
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
            val cached = snapshotCache[types]
            if (cached != null && cached.snapshot === snapshot) {
                cached.gcsPayload = encoded
            }
        }
        return encoded
    }

    private fun launchArchiveRestoreIfNeeded() {
        if (archive == null) return
        val job = synchronized(messages) {
            if (!archiveRestored.compareAndSet(false, true)) return
            scheduleArchiveOpLocked(ArchiveOp.Restore(archiveGeneration.get(), inMemoryClearEpoch))
        }
        job.start()
    }

    private fun executeRestoreOp(op: ArchiveOp.Restore) {
        val store = archive ?: return
        val now = wallClockMs()
        val restored = synchronized(archiveIoLock) {
            if (archiveGeneration.get() != op.generation) return
            store.load(
                nowMs = now,
                maxAgeMs = PUBLIC_MESSAGE_MAX_AGE_MS,
                maxFutureSkewMs = PUBLIC_PACKET_FUTURE_SKEW_MS
            )
        }
        val cap = configProvider.seenCapacity().coerceAtLeast(1)
        var addedToMemory = 0
        synchronized(messages) {
            if (archiveGeneration.get() != op.generation) return
            archiveRestoredComplete = true
            val filtered = if (excludedRestoreSenders.isEmpty()) {
                restored
            } else {
                restored.filter { it.senderID.toHexString() !in excludedRestoreSenders }
            }
            excludedRestoreSenders.clear()
            if (filtered.isEmpty()) return
            if (inMemoryClearEpoch == op.clearEpoch) {
                val existing = LinkedHashMap(messages)
                messages.clear()
                for (packet in filtered) {
                    val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                    if (id !in existing) {
                        messages[id] = packet
                        addedToMemory++
                    }
                }
                messages.putAll(existing)
                trimMapByCountLocked(messages, cap)
                if (addedToMemory > 0) {
                    mergeRestoredIntoQueuedSaveLocked(op.generation, filtered, cap)
                    if (archivePersistedRevision > 0L) {
                        archiveRevision++
                    }
                }
            } else {
                // Manager was torn down via clear(wipeArchive = false) after stop() queued a Save:
                // keep in-memory messages empty while preserving restored history in that queued Save.
                mergeRestoredIntoQueuedSaveLocked(op.generation, filtered, cap)
            }
        }
        if (addedToMemory > 0) {
            invalidateSnapshotCache()
            cleanupWakeup.trySend(Unit)
            Log.d(TAG, "Restored $addedToMemory fresh public mesh message(s) from archive")
        }
    }

    private fun mergeRestoredIntoQueuedSaveLocked(
        expectedGeneration: Long,
        restored: List<BitchatPacket>,
        cap: Int
    ) {
        for (i in archiveOpQueue.indices) {
            val queued = archiveOpQueue[i]
            if (queued is ArchiveOp.Save && queued.generation == expectedGeneration) {
                val existingById = LinkedHashMap<String, BitchatPacket>()
                for (packet in queued.snapshot) {
                    existingById[PacketIdUtil.computeIdBytes(packet).toHexString()] = packet
                }
                val merged = LinkedHashMap<String, BitchatPacket>()
                for (packet in restored) {
                    val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                    if (id !in existingById) {
                        merged[id] = packet
                    }
                }
                merged.putAll(existingById)
                trimMapByCountLocked(merged, cap)
                archiveOpQueue[i] = ArchiveOp.Save(
                    queued.generation,
                    queued.revision,
                    merged.values.toList()
                )
            }
        }
    }

    private fun isArchiveDirty(): Boolean =
        archive != null && synchronized(messages) { archiveRevision > archivePersistedRevision }

    private fun isMaintenanceIdle(): Boolean {
        if (isArchiveDirty()) return false
        if (latestAnnouncementByPeer.isNotEmpty()) return false
        if (synchronized(messages) { messages.isNotEmpty() }) return false
        if (synchronized(groupMessages) { groupMessages.isNotEmpty() }) return false
        if (synchronized(fragments) { fragments.isNotEmpty() }) return false
        if (synchronized(fileTransfers) { fileTransfers.isNotEmpty() }) return false
        return true
    }

    private fun persistArchiveIfDirty() {
        if (!isArchiveDirty()) return
        persistNow()
    }

    private fun scheduleArchiveOpLocked(op: ArchiveOp): Job {
        when (op) {
            is ArchiveOp.Restore -> {
                archiveOpQueue.removeAll { it is ArchiveOp.Restore }
                archiveOpQueue.addLast(op)
            }
            is ArchiveOp.Save -> {
                archiveOpQueue.removeAll { existing ->
                    if (existing is ArchiveOp.Restore) {
                        existing.generation < op.generation
                    } else {
                        existing.generation < op.generation ||
                            (existing.generation == op.generation && existing.revision <= op.revision)
                    }
                }
                archiveOpQueue.addLast(op)
            }
            is ArchiveOp.Wipe -> {
                archiveOpQueue.removeAll { existing ->
                    existing.generation < op.generation ||
                        (existing.generation == op.generation && existing.revision <= op.revision)
                }
                archiveOpQueue.addLast(op)
            }
        }
        val existing = archiveDrainJob
        if (existing != null && !existing.isCompleted && !existing.isCancelled) {
            return existing
        }
        val job = archiveIoScope.launch(start = CoroutineStart.LAZY) {
            drainArchiveOps()
        }
        archiveDrainJob = job
        return job
    }

    private suspend fun awaitArchivePrerequisite() {
        while (true) {
            val action: Pair<suspend () -> Unit, CompletableDeferred<Unit>>?
            val inFlight: CompletableDeferred<Unit>?
            synchronized(archivePrerequisiteLock) {
                inFlight = archivePrerequisiteInFlight
                if (inFlight == null) {
                    val prereq = archivePrerequisite
                    if (prereq != null) {
                        archivePrerequisite = null
                        val deferred = CompletableDeferred<Unit>()
                        archivePrerequisiteInFlight = deferred
                        action = prereq to deferred
                    } else {
                        action = null
                    }
                } else {
                    action = null
                }
            }
            if (inFlight != null) {
                inFlight.await()
                continue
            }
            if (action == null) return
            try {
                action.first.invoke()
            } finally {
                action.second.complete(Unit)
                synchronized(archivePrerequisiteLock) {
                    if (archivePrerequisiteInFlight === action.second) {
                        archivePrerequisiteInFlight = null
                    }
                }
            }
        }
    }

    private suspend fun drainArchiveOps() {
        val self = currentCoroutineContext()[Job]
        try {
            while (true) {
                awaitArchivePrerequisite()
                val op = synchronized(messages) {
                    if (archiveOpQueue.isEmpty()) {
                        if (archiveDrainJob === self) {
                            archiveDrainJob = null
                        }
                        return
                    }
                    archiveOpQueue.removeFirst()
                }
                when (op) {
                    is ArchiveOp.Restore -> executeRestoreOp(op)
                    is ArchiveOp.Write -> executeArchiveOp(op)
                }
            }
        } finally {
            synchronized(messages) {
                if (archiveDrainJob === self) {
                    archiveDrainJob = null
                }
            }
        }
    }

    private fun executeArchiveOp(op: ArchiveOp.Write) {
        val store = archive ?: return
        val outcome = synchronized(archiveIoLock) {
            val currentGen = archiveGeneration.get()
            if (currentGen != op.generation) {
                ArchiveWriteOutcome.STALE
            } else if (op.generation < archiveLastWrittenGeneration ||
                (op.generation == archiveLastWrittenGeneration && op.revision <= archiveLastWrittenRevision)
            ) {
                ArchiveWriteOutcome.STALE
            } else {
                val ok = when (op) {
                    is ArchiveOp.Save -> store.save(op.snapshot)
                    is ArchiveOp.Wipe -> store.wipe()
                }
                if (ok) {
                    archiveLastWrittenGeneration = op.generation
                    archiveLastWrittenRevision = op.revision
                    ArchiveWriteOutcome.WRITTEN
                } else {
                    ArchiveWriteOutcome.FAILED
                }
            }
        }

        var shouldWakeMaintenance = false
        synchronized(messages) {
            if (archiveGeneration.get() == op.generation) {
                when (outcome) {
                    ArchiveWriteOutcome.WRITTEN -> {
                        if (op.revision > archivePersistedRevision) {
                            archivePersistedRevision = op.revision
                        }
                        if (op is ArchiveOp.Wipe && archiveRevision == op.revision) {
                            archivePendingWipe = false
                        }
                    }
                    ArchiveWriteOutcome.STALE -> Unit
                    ArchiveWriteOutcome.FAILED -> {
                        if (archiveScheduledRevision == op.revision) {
                            archiveScheduledRevision = archivePersistedRevision
                        }
                        shouldWakeMaintenance = true
                    }
                }
            }
        }
        if (shouldWakeMaintenance) {
            cleanupWakeup.trySend(Unit)
        }
    }

    // Periodically remove stale announcements ONLY; 6-hour public messages remain until expiry,
    // explicit block, /clear, or panic wipe.
    private fun pruneStaleAnnouncements() {
        val now = wallClockMs()
        val stalePeers = mutableListOf<String>()

        for ((peerID, pair) in latestAnnouncementByPeer.entries) {
            val pkt = pair.second
            val age = now - pkt.timestamp.toLong()
            if (age > AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                stalePeers.add(peerID)
            }
        }

        if (stalePeers.isEmpty()) return

        for (peerID in stalePeers) {
            removeAnnouncementForPeer(peerID)
        }

        Log.d(TAG, "Pruned ${stalePeers.size} stale announcements")
    }

    private fun pruneExpiredPackets() {
        val now = wallClockMs()
        var changed = false

        val messagesPruned = synchronized(messages) {
            val pruned = messages.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }
            if (pruned && archive != null) {
                archiveRevision++
            }
            pruned
        }
        if (messagesPruned) {
            changed = true
        }

        val groupsPruned = synchronized(groupMessages) {
            groupMessages.values.removeAll { !GroupMessagePacketPolicy.isFresh(it, now) }
        }
        if (groupsPruned) changed = true

        val fragmentsPruned = synchronized(fragments) {
            fragments.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }
        }
        if (fragmentsPruned) changed = true

        val filesPruned = synchronized(fileTransfers) {
            fileTransfers.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }
        }
        if (filesPruned) changed = true

        if (changed) {
            invalidateSnapshotCache()
        }
    }

    /** Drops group messages of a peer who announced that they are leaving the mesh. */
    fun removeGroupMessagesFrom(peerID: String) {
        val key = peerID.lowercase()
        val changed = synchronized(groupMessages) {
            groupMessages.values.removeAll { it.senderID.toHexString() == key }
        }
        if (changed) invalidateSnapshotCache()
    }

    /**
     * Drops cached public messages, fragments, file transfers, and announcement from a blocked
     * peer, persisting the pruned archive immediately.
     */
    fun removePublicMessagesFrom(peerID: String) {
        val key = peerID.lowercase()
        val removedAnnouncement = latestAnnouncementByPeer.remove(key) != null
        val (removedMessages, archiveJob) = synchronized(messages) {
            val removed = messages.values.removeAll { it.senderID.toHexString() == key }
            val job = if (archive != null) {
                if (!archiveRestoredComplete) {
                    // Restore is still queued or in flight: keep unrelated archived history by
                    // filtering this sender during restore and persisting the pruned result after.
                    val currentGen = archiveGeneration.get()
                    excludedRestoreSenders.add(key)
                    if (archiveRestored.compareAndSet(false, true)) {
                        scheduleArchiveOpLocked(ArchiveOp.Restore(currentGen, inMemoryClearEpoch))
                    }
                    val nextRev = ++archiveRevision
                    archiveScheduledRevision = nextRev
                    archivePendingWipe = false
                    val snap = messages.values.filter { it.signature?.isNotEmpty() == true }
                    scheduleArchiveOpLocked(ArchiveOp.Save(currentGen, nextRev, snap))
                } else {
                    val nextGen = archiveGeneration.incrementAndGet()
                    val nextRev = ++archiveRevision
                    archiveScheduledRevision = nextRev
                    val snap = messages.values.filter { it.signature?.isNotEmpty() == true }
                    archivePendingWipe = snap.isEmpty()
                    val op = if (snap.isEmpty()) {
                        ArchiveOp.Wipe(nextGen, nextRev)
                    } else {
                        ArchiveOp.Save(nextGen, nextRev, snap)
                    }
                    scheduleArchiveOpLocked(op)
                }
            } else {
                val nextRev = ++archiveRevision
                archiveScheduledRevision = nextRev
                archivePersistedRevision = nextRev
                archivePendingWipe = false
                null
            }
            removed to job
        }
        val removedFragments = synchronized(fragments) {
            fragments.values.removeAll { it.senderID.toHexString() == key }
        }
        val removedFiles = synchronized(fileTransfers) {
            fileTransfers.values.removeAll { it.senderID.toHexString() == key }
        }
        if (removedAnnouncement || removedMessages || removedFragments || removedFiles) {
            invalidateSnapshotCache()
        }
        if (archiveJob != null) {
            cleanupWakeup.trySend(Unit)
            archiveJob.start()
        }
    }

    /**
     * Drops all cached public messages (e.g. when the user runs `/clear` on the main mesh timeline)
     * and wipes the public message archive immediately.
     */
    fun removeAllPublicMessages() {
        val (changed, wipeJob) = synchronized(messages) {
            val nextGen = archiveGeneration.incrementAndGet()
            archiveRestored.set(true)
            archiveRestoredComplete = true
            excludedRestoreSenders.clear()
            val hadAny = messages.isNotEmpty()
            messages.clear()
            val nextRev = ++archiveRevision
            val job = if (archive != null) {
                archiveScheduledRevision = nextRev
                archivePendingWipe = true
                scheduleArchiveOpLocked(ArchiveOp.Wipe(nextGen, nextRev))
            } else {
                archiveScheduledRevision = nextRev
                archivePersistedRevision = nextRev
                archivePendingWipe = false
                null
            }
            hadAny to job
        }
        if (changed) {
            invalidateSnapshotCache(clearReferences = true)
        }
        if (wipeJob != null) {
            cleanupWakeup.trySend(Unit)
            wipeJob.start()
        }
    }

    /**
     * Explicitly removes only the stored announcement for [peerID]. Does NOT delete 6-hour public
     * messages from that peer, so public mesh history survives transient disconnects and 3-minute
     * announcement staleness.
     */
    fun removeAnnouncementForPeer(peerID: String) {
        val key = peerID.lowercase()
        val removedAnnouncement = latestAnnouncementByPeer.remove(key) != null
        if (removedAnnouncement) {
            Log.d(TAG, "Removed stored announcement for peer $peerID")
            invalidateSnapshotCache()
        }
    }

    private fun trimMapByCountLocked(map: LinkedHashMap<String, BitchatPacket>, maxCount: Int) {
        while (map.size > maxCount) {
            val it = map.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else {
                break
            }
        }
    }

    private fun trimMapByCountAndBytesLocked(
        map: LinkedHashMap<String, BitchatPacket>,
        maxCount: Int,
        maxBytes: Int
    ) {
        trimMapByCountLocked(map, maxCount)
        var excess = map.values.sumOf { it.payload.size } - maxBytes
        val oldestFirst = map.values.iterator()
        while (excess > 0 && oldestFirst.hasNext()) {
            excess -= oldestFirst.next().payload.size
            oldestFirst.remove()
        }
    }
}
