package com.bitchat.android.features.video

/** Monotonic 512-packet sliding bitmap to drop cross-transport duplicates and ancient echoes. */
internal class WireSequenceWindow {
    /** The latest packet, counted on past 16 bits; -1 before the first one. */
    var highest = -1L
        private set
    private val seenBits = LongArray(8)

    fun markIfNew(seq16: Int): Boolean {
        val highest = highest
        val expanded = if (highest < 0L) {
            seq16.toLong()
        } else {
            val base = highest - (highest and 0xFFFFL)
            var candidate = base + seq16
            if (candidate - highest > 0x8000L) candidate -= 0x10000L
            if (highest - candidate > 0x8000L) candidate += 0x10000L
            candidate
        }
        if (highest < 0L) {
            this.highest = expanded
            seenBits[0] = 1L
            return true
        }
        if (expanded > highest) {
            val shift = (expanded - highest).toInt()
            if (shift >= 512) {
                seenBits.fill(0L)
            } else {
                val wordShift = shift ushr 6
                val bitShift = shift and 63
                for (i in 7 downTo 0) {
                    val src = i - wordShift
                    var v = if (src >= 0) seenBits[src] shl bitShift else 0L
                    if (bitShift != 0 && src - 1 >= 0) {
                        v = v or (seenBits[src - 1] ushr (64 - bitShift))
                    }
                    seenBits[i] = v
                }
            }
            this.highest = expanded
            seenBits[0] = seenBits[0] or 1L
            return true
        }
        val age = (highest - expanded).toInt()
        if (age >= 512) return false
        val word = age ushr 6
        val mask = 1L shl (age and 63)
        if ((seenBits[word] and mask) != 0L) return false
        seenBits[word] = seenBits[word] or mask
        return true
    }
}
