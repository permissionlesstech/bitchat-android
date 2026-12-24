package com.bitchat.android.sync

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.sync.PacketIdUtil
import com.bitchat.android.util.toHexString

/** One archive file operation, valid only while the archive is still at [generation]. */
internal sealed class GossipArchiveOp(val generation: Long, val revision: Long) {
    class Restore(generation: Long, val clearEpoch: Long) : GossipArchiveOp(generation, 0L)

    sealed class Write(generation: Long, revision: Long) : GossipArchiveOp(generation, revision)

    class Save(
        generation: Long,
        revision: Long,
        val snapshot: GossipMessageArchive.ArchiveSnapshot
    ) : Write(generation, revision)

    class Wipe(generation: Long, revision: Long) : Write(generation, revision)
}

/**
 * Archive operations waiting to run, in revision order. An operation added later replaces the
 * queued ones it makes pointless. Guarded by the [GossipPacketStore.messages] monitor.
 */
internal class GossipArchiveOpQueue {
    private val ops = ArrayDeque<GossipArchiveOp>()

    fun isEmpty(): Boolean = ops.isEmpty()

    fun removeFirst(): GossipArchiveOp = ops.removeFirst()

    fun add(op: GossipArchiveOp) {
        when (op) {
            is GossipArchiveOp.Restore -> {
                ops.removeAll { it is GossipArchiveOp.Restore }
                ops.addLast(op)
            }
            is GossipArchiveOp.Save -> {
                ops.removeAll { existing ->
                    if (existing is GossipArchiveOp.Restore) {
                        existing.generation < op.generation
                    } else {
                        existing.generation < op.generation ||
                            (existing.generation == op.generation && existing.revision <= op.revision)
                    }
                }
                ops.addLast(op)
            }
            is GossipArchiveOp.Wipe -> {
                ops.removeAll { existing ->
                    existing.generation < op.generation ||
                        (existing.generation == op.generation && existing.revision <= op.revision)
                }
                ops.addLast(op)
            }
        }
    }

    fun hasSave(generation: Long): Boolean =
        ops.any { it is GossipArchiveOp.Save && it.generation == generation }

    /** Returns whether a restore was still waiting. */
    fun removeRestores(): Boolean = ops.removeAll { it is GossipArchiveOp.Restore }

    /** Adds restored history to queued saves that were built before the archive had been read. */
    fun mergeRestoredIntoSaves(
        expectedGeneration: Long,
        restored: GossipMessageArchive.ArchiveSnapshot,
        cap: Int
    ) {
        for (i in ops.indices) {
            val queued = ops[i]
            if (queued is GossipArchiveOp.Save && queued.generation == expectedGeneration) {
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
                removeOldestEntries(merged, cap)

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
                ops[i] = GossipArchiveOp.Save(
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
}
