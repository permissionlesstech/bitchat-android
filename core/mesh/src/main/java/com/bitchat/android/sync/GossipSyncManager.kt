package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.mesh.AnnouncementIdentityValidator
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.GroupMessagePacketPolicy
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.PowerManager
import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.hexNibbleOrNegative
import com.bitchat.android.util.toHexString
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
 * - BOARD_POST: kept outside this class, in [com.bitchat.android.board.BoardStore], until it expires
 *
 * Sends type-scoped sync rounds (primary round for ANNOUNCE + MESSAGE + GROUP_MESSAGE, and BOARD_POST
 * if everything fits one filter; separate round for FRAGMENT + FILE_TRANSFER) and emits TLV 0x05
 * `sinceTimestamp` whenever the GCS filter could not cover all fresh non-announce candidates.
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
    private val archive: GossipMessageArchive? = null,
    private val archiveRestoreHandler: ArchiveRestoreHandler? = null,
    /** Live `BOARD_POST` packets. Null on devices that keep no notices, which then ask for none. */
    private val boardPacketsProvider: (() -> List<BitchatPacket>)? = null
) {
    interface Delegate {
        fun sendPacket(packet: BitchatPacket)
        fun sendPacketToPeer(peerID: String, packet: BitchatPacket)

        /**
         * [sendPacketToPeer] at a pace that leaves room for more urgent traffic. A sync reply can
         * be hundreds of packets, and one that fills the send queue delays or evicts live traffic,
         * handshakes included.
         */
        suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) = sendPacketToPeer(peerID, packet)

        fun signPacketForBroadcast(packet: BitchatPacket): BitchatPacket
    }

    interface ArchiveRestoreHandler {
        /**
         * Validates and filters restored archive entries before admission into in-memory sync
         * caches. Fail-closed implementations must verify Ed25519 signatures, identity bindings,
         * and blocklists and return only trusted entries.
         */
        fun validateRestoredArchive(
            snapshot: GossipMessageArchive.ArchiveSnapshot
        ): GossipMessageArchive.ArchiveSnapshot = snapshot

        /**
         * Projects verified restored public messages into local timeline state (e.g. AppStateStore)
         * without triggering live notifications, haptics, or sounds.
         */
        fun onPublicMessagesRestored(snapshot: GossipMessageArchive.ArchiveSnapshot)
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
        const val HISTORICAL_ANNOUNCE_MAX_AGE_MS: Long = AnnouncementIdentityValidator.HISTORICAL_MAX_AGE_MS

        const val GROUP_MESSAGE_CAPACITY: Int = 200
        const val GROUP_MESSAGE_MAX_BYTES: Int = 4 * 1024 * 1024
        const val FRAGMENT_CAPACITY: Int = 600
        const val FRAGMENT_MAX_BYTES: Int = 4 * 1024 * 1024
        const val FILE_TRANSFER_CAPACITY: Int = 200
        const val FILE_TRANSFER_MAX_BYTES: Int = 4 * 1024 * 1024

        const val MAX_RESPONSES_PER_PEER_WINDOW: Int = 8
        const val RESPONSE_RATE_LIMIT_WINDOW_MS: Long = 30_000L
        private const val MAX_PENDING_SYNC_RESPONSES: Int = 32
        private const val MEDIA_SYNC_EVERY_N_ROUNDS: Int = 3
        /** For notices that need a request of their own. */
        private const val BOARD_SYNC_EVERY_N_ROUNDS: Int = 2
        private const val HISTORICAL_ANNOUNCE_ORPHAN_GRACE_MS: Long = 30_000L
        internal const val MAX_ORPHAN_HISTORICAL_ANNOUNCEMENTS: Int = 64
        private const val MAX_UNANNOUNCED_MESSAGE_RETRIES: Int = 2
        private const val MAX_UNANNOUNCED_TRACKING_ENTRIES: Int = 2_048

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
    // - historical key-bearing announcements: retained for senders with fresh 6h MESSAGE packets
    //   so peers catching up on departed senders' public history can verify Ed25519 signatures.
    private data class StoredHistoricalAnnouncement(
        val id: String,
        val packet: BitchatPacket,
        val recordedAtMonoMs: Long
    )
    private val messageSenderAnnouncements = ConcurrentHashMap<String, StoredHistoricalAnnouncement>()

    // Per-requesting-peer response timestamps for rate limiting (max 8 per 30s)
    private val peerResponseTimestamps = ConcurrentHashMap<String, ArrayDeque<Long>>()
    // Caps repeated sends of an unannounced MESSAGE (e.g. legacy v1 archive lacking sender ANNOUNCE)
    // to the same requester so missing keys cannot trigger a 6-hour retransmit storm.
    private val unannouncedServeCounts = LinkedHashMap<Pair<String, String>, Int>()
    private val unannouncedSenderByKey = HashMap<Pair<String, String>, String>()

    // Archive coordination: all file I/O (startup restore, saves, and wipes) runs serialized off
    // the caller/main thread on a SupervisorJob-backed single-threaded IO dispatcher so stop()
    // flushes survive serviceScope teardown. Operations are enqueued onto archiveOpQueue inside
    // synchronized(messages) in exact revision order, optional cross-instance prerequisites
    // complete asynchronously before any I/O runs, and every generation/revision check + save/wipe
    // executes atomically under archiveIoLock.
    private sealed class ArchiveOp(val generation: Long, val revision: Long) {
        class Restore(generation: Long, val clearEpoch: Long) : ArchiveOp(generation, 0L)

        sealed class Write(generation: Long, revision: Long) : ArchiveOp(generation, revision)

        class Save(
            generation: Long,
            revision: Long,
            val snapshot: GossipMessageArchive.ArchiveSnapshot
        ) : Write(generation, revision)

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
        val requestedTypes: SyncTypeFlags,
        val request: RequestSyncPacket
    )

    private val pendingSyncResponses = LinkedHashMap<Pair<String, SyncTypeFlags>, PendingSyncResponse>()

    /** One reply job per requesting peer, so a slow link holds up only its own replies. */
    private val responseJobs = HashMap<String, Job>()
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
            responseJobs.values.forEach { it.cancel() }
            responseJobs.clear()
        }
        periodicJob?.cancel(); periodicJob = null
        cleanupJob?.cancel(); cleanupJob = null
    }

    @Synchronized
    fun clear(wipeArchive: Boolean = false) {
        synchronized(pendingSyncResponses) {
            pendingSyncResponses.clear()
            responseJobs.values.forEach { it.cancel() }
            responseJobs.clear()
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
        messageSenderAnnouncements.clear()
        peerResponseTimestamps.clear()
        synchronized(unannouncedServeCounts) {
            unannouncedServeCounts.clear()
            unannouncedSenderByKey.clear()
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
    fun setArchivePrerequisite(prerequisite: suspend () -> Unit) {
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
                ArchiveOp.Save(gen, rev, buildArchiveSnapshotLocked())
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
                primaryRequests(isBoardRound = true).forEach(::sendRequestSync)
            }
        }
    }

    fun scheduleInitialSyncToPeer(peerID: String, delayMs: Long = 5_000L) {
        scope.launch(ioDispatcher) {
            delay(delayMs)
            primaryRequests(isBoardRound = true).forEach { sendRequestSyncToPeer(peerID, it) }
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
                if (GroupMessagePacketPolicy.isSilentTelemetry(packet.payload)) return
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
                val sender = packet.senderID.toHexString()
                val cap = configProvider.seenCapacity().coerceAtLeast(1)
                synchronized(messages) {
                    messages[id] = packet
                    trimMapByCountLocked(messages, cap)
                    latestAnnouncementByPeer[sender]?.let { (announceId, announcePacket) ->
                        recordHistoricalAnnouncementLocked(sender, announceId, announcePacket, cap)
                    }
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
                val fragmentPayload = FragmentPayload.decode(packet.payload) ?: return
                if (!fragmentPayload.isValid()) return
                if (!SyncTypeFlags.isSyncableFragmentOriginalType(fragmentPayload.originalType)) return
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
                if (packet.timestamp > Long.MAX_VALUE.toULong()) return
                val age = now - packet.timestamp.toLong()
                if (age < -AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS) {
                    return
                }
                val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                val sender = packet.senderID.toHexString()
                val cap = configProvider.seenCapacity().coerceAtLeast(1)
                if (age <= AppConstants.Mesh.STALE_PEER_TIMEOUT_MS) {
                    latestAnnouncementByPeer[sender] = id to packet
                    while (latestAnnouncementByPeer.size > cap) {
                        val it = latestAnnouncementByPeer.entries.iterator()
                        if (it.hasNext()) { it.next(); it.remove() } else break
                    }
                    clearUnannouncedTrackingForSender(sender)
                    synchronized(messages) {
                        val hasAny = messages.values.any { it.senderID.toHexString() == sender }
                        if (hasAny) {
                            recordHistoricalAnnouncementLocked(sender, id, packet, cap)
                            if (archive != null && packet.signature?.isNotEmpty() == true) {
                                archiveRevision++
                                archivePendingWipe = false
                            }
                        }
                    }
                    invalidateSnapshotCache()
                    cleanupWakeup.trySend(Unit)
                } else if (packet.ttl == AppConstants.SYNC_TTL_HOPS &&
                    age <= HISTORICAL_ANNOUNCE_MAX_AGE_MS
                ) {
                    val updated = synchronized(messages) {
                        val recorded = recordHistoricalAnnouncementLocked(sender, id, packet, cap)
                        if (recorded &&
                            archive != null &&
                            packet.signature?.isNotEmpty() == true &&
                            messages.values.any { it.senderID.toHexString() == sender }
                        ) {
                            archiveRevision++
                            archivePendingWipe = false
                        }
                        recorded
                    }
                    clearUnannouncedTrackingForSender(sender)
                    if (updated) {
                        cleanupWakeup.trySend(Unit)
                    }
                } else {
                    Log.d(TAG, "Ignoring stale ANNOUNCE (age=${age}ms > ${AppConstants.Mesh.STALE_PEER_TIMEOUT_MS}ms)")
                    return
                }
            }
        }
    }

    private fun sendPeriodicSyncRounds(roundNumber: Int) {
        primaryRequests(isBoardRound = roundNumber % BOARD_SYNC_EVERY_N_ROUNDS == 0).forEach(::sendRequestSync)
        if (hasFreshMediaCandidates() || roundNumber % MEDIA_SYNC_EVERY_N_ROUNDS == 0) {
            sendRequestSync(buildGcsPayload(MEDIA_SYNC_TYPES))
        }
    }

    /**
     * Payloads that ask for public messages and notices, in one request if one filter holds all we
     * have. Android up to 2.2.0 ignores the requested types: a request for notices alone tells it
     * that we have no messages, and it sends all of its own.
     *
     * If they do not fit, [SyncSnapshot.sinceTimestamp] would cut off either old notices or old
     * messages, so notices get a request of their own, only in a round where [isBoardRound] is set.
     */
    private fun primaryRequests(isBoardRound: Boolean): List<ByteArray> {
        if (boardPacketsProvider == null) return listOf(buildGcsPayload(PRIMARY_SYNC_TYPES))
        val types = PRIMARY_SYNC_TYPES.union(SyncTypeFlags.BOARD)
        val everything = buildSyncSnapshot(types)
        if (everything.sinceTimestamp == null) return listOf(everything.toRequest(types))
        return listOfNotNull(
            buildGcsPayload(PRIMARY_SYNC_TYPES),
            if (isBoardRound) buildGcsPayload(SyncTypeFlags.BOARD) else null
        )
    }

    private fun boardCandidates(types: SyncTypeFlags): List<Pair<String, BitchatPacket>> {
        if (!types.contains(MessageType.BOARD_POST)) return emptyList()
        return boardPacketsProvider?.invoke().orEmpty()
            .map { PacketIdUtil.computeIdBytes(it).toHexString() to it }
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

    private fun sendRequestSync(payload: ByteArray) {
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

    private fun sendRequestSyncToPeer(peerID: String, payload: ByteArray) {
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

    fun handleRequestSync(fromPeerID: String, request: RequestSyncPacket) {
        // Per-peer rate limit: max 8 responses per 30s so one peer cannot starve others.
        if (isPeerRateLimited(fromPeerID)) {
            Log.d(TAG, "Rate-limiting REQUEST_SYNC from ${fromPeerID.take(8)}")
            return
        }

        // Peers that predate typed requests only understand public messages.
        val requestedTypes = request.types ?: SyncTypeFlags.PUBLIC_MESSAGES
        val requesterKey = fromPeerID.lowercase()
        val queueKey = requesterKey to requestedTypes

        synchronized(pendingSyncResponses) {
            val alreadyQueued = queueKey in pendingSyncResponses
            if (!alreadyQueued && !tryConsumePeerResponseQuota(fromPeerID)) {
                return
            }
            pendingSyncResponses[queueKey] = PendingSyncResponse(fromPeerID, requestedTypes, request)
            while (pendingSyncResponses.size > MAX_PENDING_SYNC_RESPONSES) {
                val oldest = pendingSyncResponses.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                } else {
                    break
                }
            }
            if (responseJobs[requesterKey]?.isActive != true) {
                val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { drainSyncResponses(requesterKey) }
                // A short reply can already be finished, and has then unregistered itself.
                if (job.isActive) responseJobs[requesterKey] = job
            }
        }
    }

    private data class ServableCandidates(
        val freshAnnouncements: Map<String, Pair<String, BitchatPacket>>,
        val historicalAnnouncements: Map<String, Pair<String, BitchatPacket>>,
        val nonAnnouncePackets: List<Pair<String, BitchatPacket>>
    )

    private fun collectServableCandidates(types: SyncTypeFlags): ServableCandidates {
        val now = wallClockMs()
        val maxAnnouncementAgeMs = AppConstants.Mesh.STALE_PEER_TIMEOUT_MS
        val freshAnnouncements = HashMap<String, Pair<String, BitchatPacket>>()
        if (types.contains(MessageType.ANNOUNCE)) {
            for ((peer, pair) in latestAnnouncementByPeer.entries) {
                if (pair.second.timestamp > Long.MAX_VALUE.toULong()) continue
                val ts = pair.second.timestamp.toLong()
                if (now - ts <= maxAnnouncementAgeMs && ts <= now + AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS) {
                    freshAnnouncements[peer] = pair
                }
            }
        }

        val nonAnnouncePackets = ArrayList<Pair<String, BitchatPacket>>()
        var prunedAny = false
        if (types.contains(MessageType.MESSAGE)) {
            synchronized(messages) {
                val removed = messages.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }
                if (removed) {
                    prunedAny = true
                    if (archive != null) archiveRevision++
                }
                for ((id, packet) in messages) {
                    nonAnnouncePackets.add(id to packet)
                }
            }
        }
        if (types.contains(MessageType.GROUP_MESSAGE)) {
            synchronized(groupMessages) {
                if (groupMessages.values.removeAll { !GroupMessagePacketPolicy.isFresh(it, now) }) {
                    prunedAny = true
                }
                for ((id, packet) in groupMessages) {
                    nonAnnouncePackets.add(id to packet)
                }
            }
        }
        if (types.contains(MessageType.FRAGMENT)) {
            synchronized(fragments) {
                if (fragments.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }) {
                    prunedAny = true
                }
                for ((id, packet) in fragments) {
                    nonAnnouncePackets.add(id to packet)
                }
            }
        }
        if (types.contains(MessageType.FILE_TRANSFER)) {
            synchronized(fileTransfers) {
                if (fileTransfers.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }) {
                    prunedAny = true
                }
                for ((id, packet) in fileTransfers) {
                    nonAnnouncePackets.add(id to packet)
                }
            }
        }
        nonAnnouncePackets.addAll(boardCandidates(types))

        val historicalAnnouncements = HashMap<String, Pair<String, BitchatPacket>>()
        if (types.contains(MessageType.ANNOUNCE) && types.contains(MessageType.MESSAGE)) {
            for ((peer, stored) in messageSenderAnnouncements.entries) {
                if (stored.packet.timestamp > Long.MAX_VALUE.toULong()) continue
                val ts = stored.packet.timestamp.toLong()
                if (now - ts <= HISTORICAL_ANNOUNCE_MAX_AGE_MS &&
                    ts <= now + AnnouncementIdentityValidator.MAX_CLOCK_SKEW_MS
                ) {
                    historicalAnnouncements[peer] = stored.id to stored.packet
                }
            }
        }

        if (prunedAny) {
            invalidateSnapshotCache()
        }
        return ServableCandidates(freshAnnouncements, historicalAnnouncements, nonAnnouncePackets)
    }

    private suspend fun drainSyncResponses(requesterKey: String) {
        val context = currentCoroutineContext()
        while (true) {
            val next = synchronized(pendingSyncResponses) {
                // A cancelled job must not unregister the one that replaced it.
                context.ensureActive()
                val queueKey = pendingSyncResponses.keys.firstOrNull { it.first == requesterKey }
                if (queueKey == null) {
                    responseJobs.remove(requesterKey)
                    return
                }
                pendingSyncResponses.remove(queueKey)
            } ?: continue

            // Decode GCS into sorted set for membership checks
            val sorted = GCSFilter.decodeToSortedSet(next.request.p, next.request.m, next.request.data)
            fun mightContain(id: ByteArray): Boolean {
                val v = GCSFilter.h64(id) % next.request.m
                val nonZeroV = if (v == 0L) 1L else v
                return GCSFilter.contains(sorted, nonZeroV)
            }

            val since = next.request.sinceTimestamp
            val candidates = collectServableCandidates(next.requestedTypes)
            val includeAnnounces = next.requestedTypes.contains(MessageType.ANNOUNCE)

            val missingNonAnnounce = ArrayList<Pair<String, BitchatPacket>>()
            val sendersWithMissingMessages = HashSet<String>()
            for ((id, packet) in candidates.nonAnnouncePackets) {
                if (since != null && packet.timestamp < since) continue
                if (mightContain(hexToBytes(id))) continue
                if (packet.type == MessageType.MESSAGE.value) {
                    val sender = packet.senderID.toHexString()
                    val hasSenderAnnounce =
                        sender in candidates.freshAnnouncements || sender in candidates.historicalAnnouncements
                    if (includeAnnounces && !hasSenderAnnounce) {
                        if (!tryConsumeUnannouncedMessageSend(requesterKey, id, sender)) {
                            continue
                        }
                    }
                    sendersWithMissingMessages.add(sender)
                }
                missingNonAnnounce.add(id to packet)
            }

            val missingAnnounces = ArrayList<Pair<String, BitchatPacket>>()
            if (includeAnnounces) {
                for ((sender, pair) in candidates.freshAnnouncements) {
                    val (id, packet) = pair
                    val withinWindow = since == null ||
                        packet.timestamp >= since ||
                        sender in sendersWithMissingMessages
                    if (!withinWindow) continue
                    if (mightContain(hexToBytes(id))) continue
                    missingAnnounces.add(pair)
                }
                for (sender in sendersWithMissingMessages) {
                    if (sender in candidates.freshAnnouncements) continue
                    val historical = candidates.historicalAnnouncements[sender] ?: continue
                    if (mightContain(hexToBytes(historical.first))) continue
                    missingAnnounces.add(historical)
                }
            }

            missingAnnounces.sortWith(
                compareBy<Pair<String, BitchatPacket>> { it.second.timestamp }.thenBy { it.first }
            )
            missingNonAnnounce.sortWith(
                compareBy<Pair<String, BitchatPacket>> { it.second.timestamp }.thenBy { it.first }
            )

            val missing = ArrayList<Pair<String, BitchatPacket>>(
                missingAnnounces.size + missingNonAnnounce.size
            ).apply {
                addAll(missingAnnounces)
                addAll(missingNonAnnounce)
            }
            missing.forEachIndexed { index, (_, packet) ->
                if (index > 0) delay(20L)
                currentCoroutineContext().ensureActive()
                delegate?.sendBulkToPeer(
                    next.peerID,
                    packet.copy(
                        ttl = AppConstants.SYNC_TTL_HOPS,
                        isSyncReply = shouldMarkSyncReply(packet)
                    )
                )
            }
        }
    }

    private fun shouldMarkSyncReply(packet: BitchatPacket): Boolean =
        when (MessageType.fromValue(packet.type)) {
            MessageType.MESSAGE,
            MessageType.GROUP_MESSAGE,
            MessageType.FILE_TRANSFER,
            MessageType.BOARD_POST -> true
            MessageType.FRAGMENT -> {
                val fragment = FragmentPayload.decode(packet.payload)
                fragment != null &&
                    fragment.isValid() &&
                    fragment.originalType != MessageType.ANNOUNCE.value &&
                    SyncTypeFlags.isSyncableFragmentOriginalType(fragment.originalType)
            }
            else -> false
        }

    private fun tryConsumeUnannouncedMessageSend(
        requesterKey: String,
        packetId: String,
        senderKey: String
    ): Boolean = synchronized(unannouncedServeCounts) {
        val key = requesterKey to packetId
        val count = unannouncedServeCounts[key] ?: 0
        if (count >= MAX_UNANNOUNCED_MESSAGE_RETRIES) {
            return false
        }
        unannouncedServeCounts.remove(key)
        unannouncedServeCounts[key] = count + 1
        unannouncedSenderByKey[key] = senderKey
        while (unannouncedServeCounts.size > MAX_UNANNOUNCED_TRACKING_ENTRIES) {
            val oldest = unannouncedServeCounts.entries.iterator()
            if (oldest.hasNext()) {
                val removedKey = oldest.next().key
                oldest.remove()
                unannouncedSenderByKey.remove(removedKey)
            } else {
                break
            }
        }
        true
    }

    private fun clearUnannouncedTrackingForSender(senderKey: String) {
        synchronized(unannouncedServeCounts) {
            if (unannouncedSenderByKey.isEmpty()) return
            val it = unannouncedSenderByKey.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.value == senderKey) {
                    unannouncedServeCounts.remove(entry.key)
                    it.remove()
                }
            }
        }
    }

    private fun recordHistoricalAnnouncementLocked(
        sender: String,
        id: String,
        packet: BitchatPacket,
        cap: Int
    ): Boolean {
        val existing = messageSenderAnnouncements[sender]
        if (existing != null && packet.timestamp < existing.packet.timestamp) {
            return false
        }
        if (existing != null && existing.id == id) {
            return false
        }
        val referencedSenders = messages.values.mapTo(HashSet()) { it.senderID.toHexString() }
        val isReferenced = sender in referencedSenders
        val orphanCap = minOf(MAX_ORPHAN_HISTORICAL_ANNOUNCEMENTS, cap)

        messageSenderAnnouncements[sender] = StoredHistoricalAnnouncement(
            id = id,
            packet = packet,
            recordedAtMonoMs = monotonicClockMs()
        )

        // Cap orphan (unreferenced) historical announces separately so an orphan TTL=0 flood can
        // never evict a departed sender who still has cached 6-hour messages.
        var orphanCount = messageSenderAnnouncements.keys.count { it !in referencedSenders }
        while (orphanCount > orphanCap) {
            val oldestOrphan = messageSenderAnnouncements.entries
                .asSequence()
                .filter { it.key !in referencedSenders }
                .minWithOrNull(
                    compareBy<Map.Entry<String, StoredHistoricalAnnouncement>> { it.value.recordedAtMonoMs }
                        .thenBy { it.value.packet.timestamp }
                ) ?: break
            if (messageSenderAnnouncements.remove(oldestOrphan.key, oldestOrphan.value)) {
                orphanCount--
            } else {
                break
            }
        }

        // Cap referenced entries at `cap`, always evicting any remaining orphans before referenced senders.
        var referencedCount = messageSenderAnnouncements.keys.count { it in referencedSenders }
        while (referencedCount > cap) {
            val victim = messageSenderAnnouncements.entries
                .asSequence()
                .filter { it.key !in referencedSenders }
                .minByOrNull { it.value.packet.timestamp }
                ?: messageSenderAnnouncements.entries.minByOrNull { it.value.packet.timestamp }
                ?: break
            val removedKey = victim.key
            if (messageSenderAnnouncements.remove(removedKey, victim.value)) {
                if (removedKey in referencedSenders) referencedCount--
            } else {
                break
            }
        }
        return isReferenced || messageSenderAnnouncements[sender]?.id == id
    }

    private fun buildArchiveSnapshotLocked(): GossipMessageArchive.ArchiveSnapshot {
        val signedMessages = messages.values.filter { it.signature?.isNotEmpty() == true }
        if (signedMessages.isEmpty()) {
            return GossipMessageArchive.ArchiveSnapshot(emptyList(), emptyList())
        }
        val senders = signedMessages.mapTo(LinkedHashSet()) { it.senderID.toHexString() }
        val announcements = ArrayList<BitchatPacket>(senders.size)
        for (sender in senders) {
            val live = latestAnnouncementByPeer[sender]?.second?.takeIf { it.signature?.isNotEmpty() == true }
            val historical = messageSenderAnnouncements[sender]?.packet?.takeIf { it.signature?.isNotEmpty() == true }
            val best = when {
                live != null && historical != null ->
                    if (live.timestamp >= historical.timestamp) live else historical
                live != null -> live
                else -> historical
            }
            if (best != null) {
                announcements.add(best)
            }
        }
        return GossipMessageArchive.ArchiveSnapshot(signedMessages, announcements)
    }

    private fun isPeerRateLimited(peerID: String): Boolean {
        val key = peerID.lowercase()
        val timestamps = peerResponseTimestamps[key] ?: return false
        val cutoff = monotonicClockMs() - RESPONSE_RATE_LIMIT_WINDOW_MS
        synchronized(timestamps) {
            while (timestamps.isNotEmpty() && timestamps.first() <= cutoff) {
                timestamps.removeFirst()
            }
            return timestamps.size >= MAX_RESPONSES_PER_PEER_WINDOW
        }
    }

    private fun tryConsumePeerResponseQuota(peerID: String): Boolean {
        val now = monotonicClockMs()
        val cutoff = now - RESPONSE_RATE_LIMIT_WINDOW_MS
        val key = peerID.lowercase()
        val timestamps = peerResponseTimestamps.getOrPut(key) { ArrayDeque() }
        synchronized(timestamps) {
            while (timestamps.isNotEmpty() && timestamps.first() <= cutoff) {
                timestamps.removeFirst()
            }
            if (timestamps.size >= MAX_RESPONSES_PER_PEER_WINDOW) {
                return false
            }
            timestamps.addLast(now)
            return true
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
    ) {
        fun toRequest(types: SyncTypeFlags): ByteArray = RequestSyncPacket(
            p = filter.p,
            m = filter.m.coerceAtLeast(1),
            data = filter.data,
            types = types,
            sinceTimestamp = sinceTimestamp
        ).encode()
    }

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

        // Notices change without [stateVersion] changing, so rounds with them are never cached.
        val isCacheable = !types.contains(MessageType.BOARD_POST)
        if (isCacheable) synchronized(snapshotCacheLock) {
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

        candidates.addAll(boardCandidates(types))

        // Stable tie-breaking makes equal caches advertise the same window on different nodes.
        // Clamp future-dated ANNOUNCE sort timestamps to the broadcast future-skew ceiling so +10m
        // announces cannot starve legitimate +2m messages out of the primary GCS filter.
        val maxFutureTimestamp = (
            if (now > Long.MAX_VALUE - BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS) {
                Long.MAX_VALUE
            } else {
                now + BroadcastPacketPolicy.PUBLIC_PACKET_FUTURE_SKEW_MS
            }
            ).coerceAtLeast(0L).toULong()
        candidates.sortWith(
            compareByDescending<Pair<String, BitchatPacket>> { (_, packet) ->
                if (packet.type == MessageType.ANNOUNCE.value) {
                    minOf(packet.timestamp, maxFutureTimestamp)
                } else {
                    packet.timestamp
                }
            }
                .thenBy { if (it.second.type == MessageType.ANNOUNCE.value) 1 else 0 }
                .thenBy { it.first }
        )
        val limit = minOf(cap, GCSFilter.estimateMaxElementsForSize(maxBytes, GCSFilter.deriveP(fpr)))
        val selectedById = linkedMapOf<String, BitchatPacket>()
        for ((id, packet) in candidates) {
            if (id in selectedById) continue
            val announcement = if (packet.type == MessageType.MESSAGE.value && types.contains(MessageType.ANNOUNCE)) {
                val sender = packet.senderID.toHexString()
                announcements[sender]?.takeUnless { it.first in selectedById }
            } else null
            val required = if (announcement == null) 1 else 2
            if (selectedById.size + required > limit) {
                if (selectedById.isEmpty() && required > limit && limit >= 1) {
                    // When limit == 1 cannot fit both a message and its sender announce, admit
                    // the candidate packet itself rather than emitting an empty GCS filter.
                    selectedById[id] = packet
                }
                break
            }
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

        if (isCacheable) synchronized(snapshotCacheLock) {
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

    fun buildGcsPayload(types: SyncTypeFlags): ByteArray {
        val snapshot = buildSyncSnapshot(types)
        synchronized(snapshotCacheLock) {
            val cached = snapshotCache[types]
            if (cached != null && cached.snapshot === snapshot) {
                cached.gcsPayload?.let { return it }
            }
        }
        val encoded = snapshot.toRequest(types)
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
        val rawRestored = synchronized(archiveIoLock) {
            if (archiveGeneration.get() != op.generation) return
            store.loadSnapshot(
                nowMs = now,
                maxAgeMs = PUBLIC_MESSAGE_MAX_AGE_MS,
                maxFutureSkewMs = PUBLIC_PACKET_FUTURE_SKEW_MS
            )
        }
        val validated = try {
            archiveRestoreHandler?.validateRestoredArchive(rawRestored) ?: rawRestored
        } catch (e: Exception) {
            Log.w(TAG, "Failed validating restored gossip archive; failing closed: ${e.message}")
            GossipMessageArchive.ArchiveSnapshot(emptyList(), emptyList())
        }
        val cap = configProvider.seenCapacity().coerceAtLeast(1)
        var addedToMemory = 0
        var uiRestoreSnapshot: GossipMessageArchive.ArchiveSnapshot? = null
        var wakeMaintenance = false
        synchronized(messages) {
            if (archiveGeneration.get() != op.generation) return
            archiveRestoredComplete = true
            val excluded = HashSet(excludedRestoreSenders)
            excludedRestoreSenders.clear()

            val filteredMessages = if (excluded.isEmpty()) {
                validated.messages
            } else {
                validated.messages.filter { it.senderID.toHexString() !in excluded }
            }
            val filteredAnnouncements = if (excluded.isEmpty()) {
                validated.announcements
            } else {
                validated.announcements.filter { it.senderID.toHexString() !in excluded }
            }
            val filteredSnapshot = GossipMessageArchive.ArchiveSnapshot(
                messages = filteredMessages,
                announcements = filteredAnnouncements
            )
            val scrubbedInvalidEntries =
                filteredMessages.size < rawRestored.messages.size ||
                    filteredAnnouncements.size < rawRestored.announcements.size
            if (filteredMessages.isEmpty()) {
                if (scrubbedInvalidEntries && inMemoryClearEpoch == op.clearEpoch) {
                    archiveRevision++
                    archivePendingWipe = messages.isEmpty()
                    wakeMaintenance = true
                }
            } else if (inMemoryClearEpoch == op.clearEpoch) {
                val existing = LinkedHashMap(messages)
                messages.clear()
                for (packet in filteredMessages) {
                    val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                    if (id !in existing) {
                        messages[id] = packet
                        addedToMemory++
                    }
                }
                messages.putAll(existing)
                trimMapByCountLocked(messages, cap)

                val retainedSenders = messages.values.mapTo(HashSet()) { it.senderID.toHexString() }
                val retainedAnnouncements = ArrayList<BitchatPacket>()
                for (announce in filteredAnnouncements) {
                    val sender = announce.senderID.toHexString()
                    if (sender !in retainedSenders) continue
                    val id = PacketIdUtil.computeIdBytes(announce).toHexString()
                    recordHistoricalAnnouncementLocked(sender, id, announce, cap)
                    retainedAnnouncements.add(announce)
                }
                val retainedMessageIds = messages.keys
                val retainedForUiMessages = filteredMessages.filter {
                    PacketIdUtil.computeIdBytes(it).toHexString() in retainedMessageIds
                }
                if (retainedForUiMessages.isNotEmpty()) {
                    uiRestoreSnapshot = GossipMessageArchive.ArchiveSnapshot(
                        messages = retainedForUiMessages,
                        announcements = retainedAnnouncements
                    )
                }

                if (addedToMemory > 0) {
                    mergeRestoredIntoQueuedSaveLocked(op.generation, filteredSnapshot, cap)
                    if (archivePersistedRevision > 0L) {
                        archiveRevision++
                    }
                }
                if (scrubbedInvalidEntries) {
                    archiveRevision++
                    wakeMaintenance = true
                }
            } else {
                // Manager was torn down via clear(wipeArchive = false) after stop() queued a Save:
                // keep in-memory messages empty while preserving restored history in that queued Save.
                mergeRestoredIntoQueuedSaveLocked(op.generation, filteredSnapshot, cap)
            }
        }
        uiRestoreSnapshot?.let { snapshot ->
            if (archiveGeneration.get() == op.generation) {
                try {
                    archiveRestoreHandler?.onPublicMessagesRestored(snapshot)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed hydrating restored public messages: ${e.message}")
                }
            }
        }
        if (addedToMemory > 0) {
            invalidateSnapshotCache()
            cleanupWakeup.trySend(Unit)
            Log.d(TAG, "Restored $addedToMemory fresh public mesh message(s) from archive")
        } else if (wakeMaintenance) {
            cleanupWakeup.trySend(Unit)
        }
    }

    private fun mergeRestoredIntoQueuedSaveLocked(
        expectedGeneration: Long,
        restored: GossipMessageArchive.ArchiveSnapshot,
        cap: Int
    ) {
        for (i in archiveOpQueue.indices) {
            val queued = archiveOpQueue[i]
            if (queued is ArchiveOp.Save && queued.generation == expectedGeneration) {
                val existingById = LinkedHashMap<String, BitchatPacket>()
                for (packet in queued.snapshot.messages) {
                    existingById[PacketIdUtil.computeIdBytes(packet).toHexString()] = packet
                }
                val merged = LinkedHashMap<String, BitchatPacket>()
                for (packet in restored.messages) {
                    val id = PacketIdUtil.computeIdBytes(packet).toHexString()
                    if (id !in existingById) {
                        merged[id] = packet
                    }
                }
                merged.putAll(existingById)
                trimMapByCountLocked(merged, cap)

                val retainedSenders = merged.values.mapTo(HashSet()) { it.senderID.toHexString() }
                val mergedAnnouncesBySender = LinkedHashMap<String, BitchatPacket>()
                for (announce in restored.announcements + queued.snapshot.announcements) {
                    val sender = announce.senderID.toHexString()
                    if (sender !in retainedSenders) continue
                    val prev = mergedAnnouncesBySender[sender]
                    if (prev == null || announce.timestamp >= prev.timestamp) {
                        mergedAnnouncesBySender[sender] = announce
                    }
                }
                archiveOpQueue[i] = ArchiveOp.Save(
                    queued.generation,
                    queued.revision,
                    GossipMessageArchive.ArchiveSnapshot(
                        messages = merged.values.toList(),
                        announcements = mergedAnnouncesBySender.values.toList()
                    )
                )
            }
        }
    }

    private fun isArchiveDirty(): Boolean =
        archive != null && synchronized(messages) { archiveRevision > archivePersistedRevision }

    private fun isMaintenanceIdle(): Boolean {
        if (isArchiveDirty()) return false
        if (latestAnnouncementByPeer.isNotEmpty()) return false
        if (messageSenderAnnouncements.isNotEmpty()) return false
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
                    is ArchiveOp.Save -> store.saveSnapshot(op.snapshot)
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

        val (messagesPruned, activeMessageSenders) = synchronized(messages) {
            val pruned = messages.values.removeAll { !BroadcastPacketPolicy.isFreshBroadcast(it, now) }
            if (pruned && archive != null) {
                archiveRevision++
            }
            val senders = messages.values.mapTo(HashSet()) { it.senderID.toHexString() }
            pruned to senders
        }
        if (messagesPruned) {
            changed = true
        }

        val nowMono = monotonicClockMs()
        val histIt = messageSenderAnnouncements.entries.iterator()
        while (histIt.hasNext()) {
            val (sender, stored) = histIt.next()
            val expiredByAge = stored.packet.timestamp > Long.MAX_VALUE.toULong() ||
                (now - stored.packet.timestamp.toLong()) > HISTORICAL_ANNOUNCE_MAX_AGE_MS
            val orphaned = sender !in activeMessageSenders &&
                (nowMono - stored.recordedAtMonoMs) > HISTORICAL_ANNOUNCE_ORPHAN_GRACE_MS
            if (expiredByAge || orphaned) {
                histIt.remove()
            }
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

        val rateCutoff = monotonicClockMs() - RESPONSE_RATE_LIMIT_WINDOW_MS
        val rateIt = peerResponseTimestamps.entries.iterator()
        while (rateIt.hasNext()) {
            val entry = rateIt.next()
            synchronized(entry.value) {
                while (entry.value.isNotEmpty() && entry.value.first() <= rateCutoff) {
                    entry.value.removeFirst()
                }
                if (entry.value.isEmpty()) {
                    rateIt.remove()
                }
            }
        }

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
        val removedHistorical = messageSenderAnnouncements.remove(key) != null
        clearUnannouncedTrackingForSender(key)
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
                    scheduleArchiveOpLocked(ArchiveOp.Save(currentGen, nextRev, buildArchiveSnapshotLocked()))
                } else {
                    val nextGen = archiveGeneration.incrementAndGet()
                    val nextRev = ++archiveRevision
                    archiveScheduledRevision = nextRev
                    val snap = buildArchiveSnapshotLocked()
                    archivePendingWipe = snap.messages.isEmpty()
                    val op = if (snap.messages.isEmpty()) {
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
        if (removedAnnouncement || removedHistorical || removedMessages || removedFragments || removedFiles) {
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
        messageSenderAnnouncements.clear()
        synchronized(unannouncedServeCounts) {
            unannouncedServeCounts.clear()
            unannouncedSenderByKey.clear()
        }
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
     * Explicitly removes only the live announcement for [peerID]. Does NOT delete 6-hour public
     * messages from that peer, and preserves their latest announcement as a historical key-bearing
     * prerequisite while any fresh 6-hour message from [peerID] remains cached.
     */
    fun removeAnnouncementForPeer(peerID: String) {
        val key = peerID.lowercase()
        val removedPair = latestAnnouncementByPeer.remove(key)
        if (removedPair != null) {
            synchronized(messages) {
                val now = wallClockMs()
                val hasFreshMessages = messages.values.any {
                    it.senderID.toHexString() == key && BroadcastPacketPolicy.isFreshBroadcast(it, now)
                }
                if (hasFreshMessages) {
                    val cap = configProvider.seenCapacity().coerceAtLeast(1)
                    recordHistoricalAnnouncementLocked(key, removedPair.first, removedPair.second, cap)
                }
            }
            Log.d(TAG, "Removed live announcement for peer $peerID")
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
