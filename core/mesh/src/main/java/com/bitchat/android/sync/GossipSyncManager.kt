package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.android.mesh.peer.AnnouncementIdentityValidator
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.sync.SyncTypeFlags
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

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
    hasPeersProvider: () -> Boolean = { true },
    syncIntervalProvider: () -> Long = { DEFAULT_SYNC_INTERVAL_MS },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    syncIntervalFlow: Flow<Long>? = null,
    monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    archive: GossipMessageArchive? = null,
    archiveRestoreHandler: ArchiveRestoreHandler? = null,
    /** Live `BOARD_POST` packets. Null on devices that keep no notices, which then ask for none. */
    boardPacketsProvider: (() -> List<BitchatPacket>)? = null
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
        private const val MEDIA_SYNC_EVERY_N_ROUNDS: Int = 3
        /** For notices that need a request of their own. */
        private const val BOARD_SYNC_EVERY_N_ROUNDS: Int = 2
        internal const val MAX_ORPHAN_HISTORICAL_ANNOUNCEMENTS: Int = 64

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

    private val store = GossipPacketStore(monotonicClockMs)
    private val responseLimiter = PeerResponseLimiter(monotonicClockMs)
    private val unannouncedLimiter = UnannouncedMessageLimiter()
    private val scheduler = GossipSyncScheduler(
        scope = scope,
        ioDispatcher = ioDispatcher,
        monotonicClockMs = monotonicClockMs,
        hasPeersProvider = hasPeersProvider,
        syncIntervalProvider = syncIntervalProvider,
        syncIntervalFlow = syncIntervalFlow,
        sendPeriodicSyncRounds = ::sendPeriodicSyncRounds,
        // Flush dirty archive when power/background profile transitions.
        onIntervalChanged = ::persistArchiveIfDirty,
        isMaintenanceIdle = ::isMaintenanceIdle,
        runMaintenance = ::runMaintenance
    )
    private val archiveCoordinator = GossipArchiveCoordinator(
        archive = archive,
        restoreHandler = archiveRestoreHandler,
        store = store,
        configProvider = configProvider,
        wallClockMs = wallClockMs,
        ioDispatcher = ioDispatcher,
        wakeMaintenance = scheduler::wakeMaintenance
    )
    private val board = BoardSyncSource(boardPacketsProvider)
    private val snapshotBuilder = SyncSnapshotBuilder(store, archiveCoordinator, board, configProvider, wallClockMs)
    private val intake = GossipPacketIntake(
        store = store,
        archive = archiveCoordinator,
        unannouncedLimiter = unannouncedLimiter,
        configProvider = configProvider,
        wallClockMs = wallClockMs,
        wakeMaintenance = scheduler::wakeMaintenance
    )
    private val responder = SyncResponder(
        scope = scope,
        store = store,
        archive = archiveCoordinator,
        board = board,
        responseLimiter = responseLimiter,
        unannouncedLimiter = unannouncedLimiter,
        wallClockMs = wallClockMs,
        sendToPeer = { peerID, packet -> delegate?.sendBulkToPeer(peerID, packet) }
    )

    fun start() {
        archiveCoordinator.launchRestoreIfNeeded()
        scheduler.start()
    }

    @Synchronized
    fun stop() {
        persistNow()
        responder.cancelAll()
        scheduler.stop()
    }

    @Synchronized
    fun clear(wipeArchive: Boolean = false) {
        responder.cancelAll()
        val wipeJob = synchronized(store.messages) {
            store.messages.clear()
            if (wipeArchive) {
                archiveCoordinator.scheduleWipeLocked()
            } else {
                archiveCoordinator.onMemoryClearedLocked()
                null
            }
        }
        store.groupMessages.clear()
        store.fragments.clear()
        store.fileTransfers.clear()
        store.latestAnnouncementByPeer.clear()
        store.messageSenderAnnouncements.clear()
        responseLimiter.clear()
        unannouncedLimiter.clear()
        store.markChanged()
        snapshotBuilder.clearCache()
        if (wipeJob != null) {
            scheduler.wakeMaintenance()
            wipeJob.start()
        }
        Log.d(TAG, "Cleared gossip sync caches (wipeArchive=$wipeArchive)")
    }

    /**
     * Registers an asynchronous prerequisite (such as a retiring manager's [awaitArchiveIdle])
     * that must complete before this manager performs any archive restore, save, or wipe I/O.
     */
    fun setArchivePrerequisite(prerequisite: suspend () -> Unit) {
        archiveCoordinator.addPrerequisite(prerequisite)
    }

    /** Schedules an off-main-thread flush of the dirty public message archive (e.g. on stop/background). */
    fun persistNow(): Job? = archiveCoordinator.persistNow()

    /** Suspends until all previously queued archive restore/save/wipe tasks have completed. */
    suspend fun awaitArchiveIdle() {
        archiveCoordinator.awaitIdle()
    }

    fun scheduleInitialSyncToPeer(peerID: String, delayMs: Long = 5_000L) {
        scope.launch(ioDispatcher) {
            delay(delayMs)
            snapshotBuilder.primaryRequests(isBoardRound = true).forEach { sendRequestSyncToPeer(peerID, it) }
        }
    }

    fun onPublicPacketSeen(packet: BitchatPacket) {
        intake.onPublicPacketSeen(packet)
    }

    fun handleRequestSync(fromPeerID: String, request: RequestSyncPacket) {
        responder.handleRequestSync(fromPeerID, request)
    }

    private fun sendPeriodicSyncRounds(roundNumber: Int) {
        snapshotBuilder.primaryRequests(isBoardRound = roundNumber % BOARD_SYNC_EVERY_N_ROUNDS == 0)
            .forEach(::sendRequestSync)
        if (store.hasFreshMediaCandidates(wallClockMs()) || roundNumber % MEDIA_SYNC_EVERY_N_ROUNDS == 0) {
            sendRequestSync(buildGcsPayload(MEDIA_SYNC_TYPES))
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

    // Kept with zero arguments for reflection-based tests (e.g. GossipSyncLoadTest).
    private fun buildGcsPayload(): ByteArray = buildGcsPayload(PRIMARY_SYNC_TYPES)

    fun buildGcsPayload(types: SyncTypeFlags): ByteArray = snapshotBuilder.buildGcsPayload(types)

    private fun persistArchiveIfDirty() {
        archiveCoordinator.persistIfDirty()
    }

    private fun isMaintenanceIdle(): Boolean = !archiveCoordinator.isDirty() && store.isEmpty()

    private fun runMaintenance() {
        pruneStaleAnnouncements()
        pruneExpiredPackets()
        persistArchiveIfDirty()
    }

    // Periodically remove stale announcements ONLY; 6-hour public messages remain until expiry,
    // explicit block, /clear, or panic wipe.
    private fun pruneStaleAnnouncements() {
        val stalePeers = store.peersWithStaleAnnouncements(wallClockMs())
        if (stalePeers.isEmpty()) return

        for (peerID in stalePeers) {
            removeAnnouncementForPeer(peerID)
        }

        Log.d(TAG, "Pruned ${stalePeers.size} stale announcements")
    }

    private fun pruneExpiredPackets() {
        val now = wallClockMs()
        var changed = false

        val (messagesPruned, activeMessageSenders) = synchronized(store.messages) {
            val pruned = store.removeExpiredMessagesLocked(now)
            if (pruned) {
                archiveCoordinator.markMessagesExpiredLocked()
            }
            val senders = store.messages.values.mapTo(HashSet()) { it.senderID.toHexString() }
            pruned to senders
        }
        if (messagesPruned) changed = true

        store.removeUnneededHistoricalAnnouncements(now, activeMessageSenders)

        if (store.groupMessages.removeExpired(now)) changed = true
        if (store.fragments.removeExpired(now)) changed = true
        if (store.fileTransfers.removeExpired(now)) changed = true

        responseLimiter.removeExpired()

        if (changed) {
            store.markChanged()
        }
    }

    /** Drops group messages of a peer who announced that they are leaving the mesh. */
    fun removeGroupMessagesFrom(peerID: String) {
        val changed = store.groupMessages.removeFrom(peerID.lowercase())
        if (changed) store.markChanged()
    }

    /**
     * Drops cached public messages, fragments, file transfers, and announcement from a blocked
     * peer, persisting the pruned archive immediately.
     */
    fun removePublicMessagesFrom(peerID: String) {
        val key = peerID.lowercase()
        val removedAnnouncement = store.latestAnnouncementByPeer.remove(key) != null
        val removedHistorical = store.messageSenderAnnouncements.remove(key) != null
        unannouncedLimiter.forgetSender(key)
        val (removedMessages, archiveJob) = synchronized(store.messages) {
            val removed = store.messages.values.removeAll { it.senderID.toHexString() == key }
            removed to archiveCoordinator.onSenderRemovedLocked(key)
        }
        val removedFragments = store.fragments.removeFrom(key)
        val removedFiles = store.fileTransfers.removeFrom(key)
        if (removedAnnouncement || removedHistorical || removedMessages || removedFragments || removedFiles) {
            store.markChanged()
        }
        if (archiveJob != null) {
            scheduler.wakeMaintenance()
            archiveJob.start()
        }
    }

    /**
     * Drops all cached public messages (e.g. when the user runs `/clear` on the main mesh timeline)
     * and wipes the public message archive immediately.
     */
    fun removeAllPublicMessages() {
        store.messageSenderAnnouncements.clear()
        unannouncedLimiter.clear()
        val (changed, wipeJob) = synchronized(store.messages) {
            // First, so that a restore checking the generation without the lock sees it has expired.
            val wipeJob = archiveCoordinator.scheduleWipeLocked()
            val hadAny = store.messages.isNotEmpty()
            store.messages.clear()
            hadAny to wipeJob
        }
        if (changed) {
            store.markChanged()
            snapshotBuilder.clearCache()
        }
        if (wipeJob != null) {
            scheduler.wakeMaintenance()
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
        val removedPair = store.latestAnnouncementByPeer.remove(key)
        if (removedPair != null) {
            synchronized(store.messages) {
                val now = wallClockMs()
                val hasFreshMessages = store.messages.values.any {
                    it.senderID.toHexString() == key && BroadcastPacketPolicy.isFreshBroadcast(it, now)
                }
                if (hasFreshMessages) {
                    val cap = configProvider.seenCapacity().coerceAtLeast(1)
                    store.recordHistoricalAnnouncementLocked(key, removedPair.first, removedPair.second, cap)
                }
            }
            Log.d(TAG, "Removed live announcement for peer $peerID")
            store.markChanged()
        }
    }
}
