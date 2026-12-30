package com.bitchat.android.mesh.incoming

import com.bitchat.android.protocol.BitchatPacket

/**
 * Fast O(1) sliding-window dedup for high-rate live VIDEO_FRAME streams, keyed by peer and stream:
 * avoids SHA-256 hashing and flooding the duplicate cache of [SecurityManager].
 */
internal class VideoFrameDeduplicator {
    private val videoDedupLock = Any()
    private val videoDedupWindows = object : LinkedHashMap<String, VideoStreamDedupWindow>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VideoStreamDedupWindow>?): Boolean =
            size > MAX_VIDEO_DEDUP_STREAMS
    }

    /** Whether [packet] carries the stream ID and sequence number that [isDuplicate] and [markSeen] need. */
    fun canTrack(packet: BitchatPacket): Boolean = packet.payload.size >= 10

    fun isDuplicate(packet: BitchatPacket, peerID: String): Boolean {
        val streamKey = videoStreamDedupKey(peerID, packet.payload)
        val seq16 = sequenceOf(packet.payload)
        return synchronized(videoDedupLock) {
            videoDedupWindows[streamKey]?.isDuplicate(seq16) == true
        }
    }

    /** Records a verified packet. Returns false when it was recorded before or is too old. */
    fun markSeen(packet: BitchatPacket, peerID: String): Boolean {
        val streamKey = videoStreamDedupKey(peerID, packet.payload)
        val seq16 = sequenceOf(packet.payload)
        return synchronized(videoDedupLock) {
            videoDedupWindows.getOrPut(streamKey, ::VideoStreamDedupWindow).markSeen(seq16)
        }
    }

    fun clear() {
        synchronized(videoDedupLock) {
            videoDedupWindows.clear()
        }
    }

    private fun sequenceOf(payload: ByteArray): Int =
        ((payload[8].toInt() and 0xFF) shl 8) or (payload[9].toInt() and 0xFF)

    private fun videoStreamDedupKey(peerID: String, payload: ByteArray): String {
        val sb = StringBuilder(peerID.length + 17)
        sb.append(peerID).append(':')
        val hex = "0123456789abcdef"
        for (i in 0 until 8) {
            val b = payload[i].toInt() and 0xFF
            sb.append(hex[b ushr 4]).append(hex[b and 0x0F])
        }
        return sb.toString()
    }

    private companion object {
        const val MAX_VIDEO_DEDUP_STREAMS = 32
    }
}

/** Compact 256-packet sliding sequence bitmap for high-rate VIDEO_FRAME deduplication. */
private class VideoStreamDedupWindow {
    var highest: Long = -1L
    val bits = LongArray(4) // 256 bits

    private fun expand(seq16: Int): Long {
        if (highest < 0L) return seq16.toLong()
        val base = highest - (highest and 0xFFFFL)
        var candidate = base + seq16
        if (candidate - highest > 0x8000L) candidate -= 0x10000L
        if (highest - candidate > 0x8000L) candidate += 0x10000L
        return candidate
    }

    fun isDuplicate(seq16: Int): Boolean {
        if (highest < 0L) return false
        val seq = expand(seq16)
        if (seq > highest) return false
        val age = (highest - seq).toInt()
        if (age >= 256) return true
        return ((bits[age ushr 6] ushr (age and 63)) and 1L) != 0L
    }

    fun markSeen(seq16: Int): Boolean {
        val seq = expand(seq16)
        if (highest < 0L) {
            highest = seq
            bits[0] = 1L
            return true
        }
        if (seq > highest) {
            val shift = (seq - highest).toInt()
            if (shift >= 256) {
                bits.fill(0L)
            } else {
                shiftUp(shift)
            }
            highest = seq
            bits[0] = bits[0] or 1L
            return true
        }
        val age = (highest - seq).toInt()
        if (age >= 256) return false
        val word = age ushr 6
        val mask = 1L shl (age and 63)
        if ((bits[word] and mask) != 0L) return false
        bits[word] = bits[word] or mask
        return true
    }

    private fun shiftUp(shift: Int) {
        val wordShift = shift ushr 6
        val bitShift = shift and 63
        for (i in 3 downTo 0) {
            val src = i - wordShift
            var v = if (src >= 0) bits[src] shl bitShift else 0L
            if (bitShift != 0 && src - 1 >= 0) {
                v = v or (bits[src - 1] ushr (64 - bitShift))
            }
            bits[i] = v
        }
    }
}
