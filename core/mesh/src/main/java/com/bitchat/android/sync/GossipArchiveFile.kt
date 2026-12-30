package com.bitchat.android.sync

import java.util.concurrent.atomic.AtomicLong

/**
 * Reads and writes the archive file. The generation/revision check and the I/O it allows are one
 * atomic step, so a stale save can never overwrite a newer save or wipe.
 */
internal class GossipArchiveFile(
    private val archive: GossipMessageArchive,
    private val currentGeneration: AtomicLong
) {
    enum class WriteOutcome { WRITTEN, STALE, FAILED }

    private val ioLock = Any()
    private var lastWrittenGeneration: Long = -1L
    private var lastWrittenRevision: Long = 0L

    /** Returns null when [generation] is no longer current. */
    fun load(generation: Long, nowMs: Long): GossipMessageArchive.ArchiveSnapshot? =
        synchronized(ioLock) {
            if (currentGeneration.get() != generation) return null
            archive.loadSnapshot(
                nowMs = nowMs,
                maxAgeMs = GossipSyncManager.PUBLIC_MESSAGE_MAX_AGE_MS,
                maxFutureSkewMs = GossipSyncManager.PUBLIC_PACKET_FUTURE_SKEW_MS
            )
        }

    fun write(op: GossipArchiveOp.Write): WriteOutcome = synchronized(ioLock) {
        val currentGen = currentGeneration.get()
        if (currentGen != op.generation) {
            WriteOutcome.STALE
        } else if (op.generation < lastWrittenGeneration ||
            (op.generation == lastWrittenGeneration && op.revision <= lastWrittenRevision)
        ) {
            WriteOutcome.STALE
        } else {
            val ok = when (op) {
                is GossipArchiveOp.Save -> archive.saveSnapshot(op.snapshot)
                is GossipArchiveOp.Wipe -> archive.wipe()
            }
            if (ok) {
                lastWrittenGeneration = op.generation
                lastWrittenRevision = op.revision
                WriteOutcome.WRITTEN
            } else {
                WriteOutcome.FAILED
            }
        }
    }
}
