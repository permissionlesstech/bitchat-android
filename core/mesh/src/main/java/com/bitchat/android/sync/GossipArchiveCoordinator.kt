package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.sync.PacketIdUtil
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Keeps the public message archive in step with [GossipPacketStore.messages].
 *
 * All file I/O (startup restore, saves, and wipes) runs serialized off the caller/main thread on a
 * SupervisorJob-backed single-threaded IO dispatcher so stop() flushes survive serviceScope
 * teardown. Operations are enqueued onto [opQueue] inside synchronized(messages) in exact revision
 * order, and optional cross-instance prerequisites complete asynchronously before any I/O runs.
 *
 * All `var` state here is guarded by the [GossipPacketStore.messages] monitor. Functions named
 * `...Locked` expect the caller to hold it; a job they return is lazy and must be started after
 * the monitor is released.
 */
internal class GossipArchiveCoordinator(
    archive: GossipMessageArchive?,
    private val restoreHandler: GossipSyncManager.ArchiveRestoreHandler?,
    private val store: GossipPacketStore,
    private val configProvider: GossipSyncManager.ConfigProvider,
    private val wallClockMs: () -> Long,
    ioDispatcher: CoroutineDispatcher,
    private val wakeMaintenance: () -> Unit
) {
    private val messages = store.messages
    private val archiveGeneration = AtomicLong(0L)
    private val archiveFile: GossipArchiveFile? = archive?.let { GossipArchiveFile(it, archiveGeneration) }
    private val prerequisite = GossipArchivePrerequisite()

    private val archiveRestored = AtomicBoolean(false)
    private var archiveRestoredComplete: Boolean = (archive == null)
    private val excludedRestoreSenders = HashSet<String>()
    private var inMemoryClearEpoch: Long = 0L
    private var archiveRevision: Long = 0L
    private var archiveScheduledRevision: Long = 0L
    private var archivePersistedRevision: Long = 0L
    private var archivePendingWipe: Boolean = false
    private val opQueue = GossipArchiveOpQueue()
    private var archiveDrainJob: Job? = null
    @OptIn(ExperimentalCoroutinesApi::class)
    private val archiveIoScope = CoroutineScope(SupervisorJob() + ioDispatcher.limitedParallelism(1))

    /** Registers work that must complete before any archive restore, save, or wipe I/O. */
    fun addPrerequisite(action: suspend () -> Unit) {
        prerequisite.add(action)
    }

    fun launchRestoreIfNeeded() {
        if (archiveFile == null) return
        val job = synchronized(messages) {
            if (!archiveRestored.compareAndSet(false, true)) return
            scheduleOpLocked(GossipArchiveOp.Restore(archiveGeneration.get(), inMemoryClearEpoch))
        }
        job.start()
    }

    fun persistNow(): Job? {
        if (archiveFile == null) return null
        val job = synchronized(messages) {
            if (archiveRevision <= archiveScheduledRevision) return null
            val gen = archiveGeneration.get()
            val rev = archiveRevision
            archiveScheduledRevision = rev
            val op = if (archivePendingWipe) {
                GossipArchiveOp.Wipe(gen, rev)
            } else {
                GossipArchiveOp.Save(gen, rev, buildArchiveSnapshotLocked())
            }
            scheduleOpLocked(op)
        }
        job.start()
        return job
    }

    fun persistIfDirty() {
        if (!isDirty()) return
        persistNow()
    }

    fun isDirty(): Boolean =
        archiveFile != null && synchronized(messages) { archiveRevision > archivePersistedRevision }

    /** Suspends until all previously queued archive restore/save/wipe tasks have completed on [archiveIoScope]. */
    suspend fun awaitIdle() {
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
                    prerequisite.await()
                } finally {
                    done.complete(Unit)
                }
            }
            done.await()
            if (synchronized(messages) { opQueue.isEmpty() && archiveDrainJob == null }) {
                return
            }
        }
    }

    /** Marks the archive dirty after a cached message, or the announcement of its sender, came in. */
    fun markPacketStoredLocked(packet: BitchatPacket) {
        if (archiveFile != null && packet.signature?.isNotEmpty() == true) {
            archiveRevision++
            archivePendingWipe = false
        }
    }

    fun markMessagesExpiredLocked() {
        if (archiveFile != null) {
            archiveRevision++
        }
    }

    /** Follows up on messages dropped from memory only: the archive keeps what it has. */
    fun onMemoryClearedLocked() {
        inMemoryClearEpoch++
        val currentGen = archiveGeneration.get()
        val hasPendingSaveForCurrentGen = opQueue.hasSave(currentGen)
        if (!hasPendingSaveForCurrentGen) {
            if (opQueue.removeRestores()) {
                archiveRestored.set(false)
            }
        }
        if (!archivePendingWipe) {
            val nextRev = ++archiveRevision
            archiveScheduledRevision = nextRev
            archivePersistedRevision = nextRev
        }
    }

    /** Schedules a wipe that also outdates every restore and save queued or running so far. */
    fun scheduleWipeLocked(): Job? {
        val wipeGen = archiveGeneration.incrementAndGet()
        archiveRestored.set(true)
        archiveRestoredComplete = true
        excludedRestoreSenders.clear()
        val nextRev = ++archiveRevision
        return if (archiveFile != null) {
            archiveScheduledRevision = nextRev
            archivePendingWipe = true
            scheduleOpLocked(GossipArchiveOp.Wipe(wipeGen, nextRev))
        } else {
            archiveScheduledRevision = nextRev
            archivePersistedRevision = nextRev
            archivePendingWipe = false
            null
        }
    }

    /** Schedules a rewrite without [senderKey], whose messages have just left the store. */
    fun onSenderRemovedLocked(senderKey: String): Job? =
        if (archiveFile != null) {
            if (!archiveRestoredComplete) {
                // Restore is still queued or in flight: keep unrelated archived history by
                // filtering this sender during restore and persisting the pruned result after.
                val currentGen = archiveGeneration.get()
                excludedRestoreSenders.add(senderKey)
                if (archiveRestored.compareAndSet(false, true)) {
                    scheduleOpLocked(GossipArchiveOp.Restore(currentGen, inMemoryClearEpoch))
                }
                val nextRev = ++archiveRevision
                archiveScheduledRevision = nextRev
                archivePendingWipe = false
                scheduleOpLocked(GossipArchiveOp.Save(currentGen, nextRev, buildArchiveSnapshotLocked()))
            } else {
                val nextGen = archiveGeneration.incrementAndGet()
                val nextRev = ++archiveRevision
                archiveScheduledRevision = nextRev
                val snap = buildArchiveSnapshotLocked()
                archivePendingWipe = snap.messages.isEmpty()
                val op = if (snap.messages.isEmpty()) {
                    GossipArchiveOp.Wipe(nextGen, nextRev)
                } else {
                    GossipArchiveOp.Save(nextGen, nextRev, snap)
                }
                scheduleOpLocked(op)
            }
        } else {
            val nextRev = ++archiveRevision
            archiveScheduledRevision = nextRev
            archivePersistedRevision = nextRev
            archivePendingWipe = false
            null
        }

    private fun buildArchiveSnapshotLocked(): GossipMessageArchive.ArchiveSnapshot {
        val signedMessages = messages.values.filter { it.signature?.isNotEmpty() == true }
        if (signedMessages.isEmpty()) {
            return GossipMessageArchive.ArchiveSnapshot(emptyList(), emptyList())
        }
        val senders = signedMessages.mapTo(LinkedHashSet()) { it.senderID.toHexString() }
        val announcements = ArrayList<BitchatPacket>(senders.size)
        for (sender in senders) {
            val live = store.latestAnnouncementByPeer[sender]?.second
                ?.takeIf { it.signature?.isNotEmpty() == true }
            val historical = store.messageSenderAnnouncements[sender]?.packet
                ?.takeIf { it.signature?.isNotEmpty() == true }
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

    private fun scheduleOpLocked(op: GossipArchiveOp): Job {
        opQueue.add(op)
        val existing = archiveDrainJob
        if (existing != null && !existing.isCompleted && !existing.isCancelled) {
            return existing
        }
        val job = archiveIoScope.launch(start = CoroutineStart.LAZY) {
            drainOps()
        }
        archiveDrainJob = job
        return job
    }

    private suspend fun drainOps() {
        val self = currentCoroutineContext()[Job]
        try {
            while (true) {
                prerequisite.await()
                val op = synchronized(messages) {
                    if (opQueue.isEmpty()) {
                        if (archiveDrainJob === self) {
                            archiveDrainJob = null
                        }
                        return
                    }
                    opQueue.removeFirst()
                }
                when (op) {
                    is GossipArchiveOp.Restore -> executeRestoreOp(op)
                    is GossipArchiveOp.Write -> executeWriteOp(op)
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

    private fun executeRestoreOp(op: GossipArchiveOp.Restore) {
        val file = archiveFile ?: return
        val now = wallClockMs()
        val rawRestored = file.load(op.generation, now) ?: return
        val validated = try {
            restoreHandler?.validateRestoredArchive(rawRestored) ?: rawRestored
        } catch (e: Exception) {
            Log.w(TAG, "Failed validating restored gossip archive; failing closed: ${e.message}")
            GossipMessageArchive.ArchiveSnapshot(emptyList(), emptyList())
        }
        val cap = configProvider.seenCapacity().coerceAtLeast(1)
        var addedToMemory = 0
        var uiRestoreSnapshot: GossipMessageArchive.ArchiveSnapshot? = null
        var shouldWakeMaintenance = false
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
                    shouldWakeMaintenance = true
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
                removeOldestEntries(messages, cap)

                val retainedSenders = messages.values.mapTo(HashSet()) { it.senderID.toHexString() }
                val retainedAnnouncements = ArrayList<BitchatPacket>()
                for (announce in filteredAnnouncements) {
                    val sender = announce.senderID.toHexString()
                    if (sender !in retainedSenders) continue
                    val id = PacketIdUtil.computeIdBytes(announce).toHexString()
                    store.recordHistoricalAnnouncementLocked(sender, id, announce, cap)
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
                    opQueue.mergeRestoredIntoSaves(op.generation, filteredSnapshot, cap)
                    if (archivePersistedRevision > 0L) {
                        archiveRevision++
                    }
                }
                if (scrubbedInvalidEntries) {
                    archiveRevision++
                    shouldWakeMaintenance = true
                }
            } else {
                // Manager was torn down via clear(wipeArchive = false) after stop() queued a Save:
                // keep in-memory messages empty while preserving restored history in that queued Save.
                opQueue.mergeRestoredIntoSaves(op.generation, filteredSnapshot, cap)
            }
        }
        uiRestoreSnapshot?.let { snapshot ->
            if (archiveGeneration.get() == op.generation) {
                try {
                    restoreHandler?.onPublicMessagesRestored(snapshot)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed hydrating restored public messages: ${e.message}")
                }
            }
        }
        if (addedToMemory > 0) {
            store.markChanged()
            wakeMaintenance()
            Log.d(TAG, "Restored $addedToMemory fresh public mesh message(s) from archive")
        } else if (shouldWakeMaintenance) {
            wakeMaintenance()
        }
    }

    private fun executeWriteOp(op: GossipArchiveOp.Write) {
        val file = archiveFile ?: return
        val outcome = file.write(op)

        var shouldWakeMaintenance = false
        synchronized(messages) {
            if (archiveGeneration.get() == op.generation) {
                when (outcome) {
                    GossipArchiveFile.WriteOutcome.WRITTEN -> {
                        if (op.revision > archivePersistedRevision) {
                            archivePersistedRevision = op.revision
                        }
                        if (op is GossipArchiveOp.Wipe && archiveRevision == op.revision) {
                            archivePendingWipe = false
                        }
                    }
                    GossipArchiveFile.WriteOutcome.STALE -> Unit
                    GossipArchiveFile.WriteOutcome.FAILED -> {
                        if (archiveScheduledRevision == op.revision) {
                            archiveScheduledRevision = archivePersistedRevision
                        }
                        shouldWakeMaintenance = true
                    }
                }
            }
        }
        if (shouldWakeMaintenance) {
            wakeMaintenance()
        }
    }

    private companion object {
        const val TAG = "GossipSyncManager"
    }
}
