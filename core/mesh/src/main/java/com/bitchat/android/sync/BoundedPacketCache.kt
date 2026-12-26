package com.bitchat.android.sync

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.toHexString

/** Thread-safe packets of one kind in arrival order, bounded by count, payload bytes and freshness. */
internal class BoundedPacketCache(
    private val maxCount: Int,
    private val maxBytes: Int,
    private val isFresh: (packet: BitchatPacket, nowMs: Long) -> Boolean
) {
    private val packets = LinkedHashMap<String, BitchatPacket>()

    fun add(id: String, packet: BitchatPacket) {
        synchronized(packets) {
            packets[id] = packet
            trimToLimitsLocked()
        }
    }

    /** Returns whether any packet had expired. */
    fun removeExpired(nowMs: Long): Boolean = synchronized(packets) { removeExpiredLocked(nowMs) }

    /** Adds every fresh packet to [target] and returns whether any other packet had expired. */
    fun collectFresh(nowMs: Long, target: MutableList<Pair<String, BitchatPacket>>): Boolean =
        synchronized(packets) {
            val removed = removeExpiredLocked(nowMs)
            for ((id, packet) in packets) {
                target.add(id to packet)
            }
            removed
        }

    /** Returns whether anything from [senderKey] was cached. */
    fun removeFrom(senderKey: String): Boolean = synchronized(packets) {
        packets.values.removeAll { it.senderID.toHexString() == senderKey }
    }

    fun hasFresh(nowMs: Long): Boolean = synchronized(packets) { packets.values.any { isFresh(it, nowMs) } }

    fun isNotEmpty(): Boolean = synchronized(packets) { packets.isNotEmpty() }

    fun clear() {
        synchronized(packets) { packets.clear() }
    }

    private fun removeExpiredLocked(nowMs: Long): Boolean = packets.values.removeAll { !isFresh(it, nowMs) }

    private fun trimToLimitsLocked() {
        removeOldestEntries(packets, maxCount)
        var excess = packets.values.sumOf { it.payload.size } - maxBytes
        val oldestFirst = packets.values.iterator()
        while (excess > 0 && oldestFirst.hasNext()) {
            excess -= oldestFirst.next().payload.size
            oldestFirst.remove()
        }
    }
}

/** Drops the oldest entries until at most [maxCount] remain. The caller holds the lock of [map]. */
internal fun removeOldestEntries(map: LinkedHashMap<String, BitchatPacket>, maxCount: Int) {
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
