package com.bitchat.android.sync

import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.ln

/**
 * Golomb-Coded Set (GCS) filter implementation for sync.
 *
 * Hashing:
 * - h64(id) = first 8 bytes of SHA-256 over the 16-byte PacketId (big-endian unsigned)
 * - Map to range [0, M) via (h64 % M)
 *
 * Encoding (v1):
 * - Sort mapped values ascending; encode deltas (first is v0, then vi - v{i-1}) as positive integers
 * - For each delta x >= 1, write Golomb-Rice code with parameter P:
 *   q = (x - 1) >> P (unary q ones followed by a zero), then P low bits r = (x - 1) & ((1<<P)-1)
 * - Bitstream is packed MSB-first in each byte.
 */
object GCSFilter {
    /**
     * Highest Golomb-Rice parameter accepted from the wire. P maps to an FPR of
     * ~1/2^P; beyond 32 the remainder width exceeds any practical filter, and
     * the shifts in decode silently wrap (Kotlin shifts use the low 6 bits of
     * the count) into garbage values.
     */
    const val MAX_P = 32

    data class Params(
        val p: Int,                 // Golomb-Rice parameter (>= 1)
        val m: Long,                // Range M = N * 2^P
        val data: ByteArray,        // Encoded GR bitstream
        val includedCount: Int = 0  // Exact count of input IDs encoded after maxBytes trimming
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Params) return false
            return p == other.p &&
                m == other.m &&
                data.contentEquals(other.data) &&
                includedCount == other.includedCount
        }

        override fun hashCode(): Int {
            var result = p
            result = 31 * result + m.hashCode()
            result = 31 * result + data.contentHashCode()
            result = 31 * result + includedCount
            return result
        }
    }

    // Derive P from target FPR; FPR ~= 1 / 2^P
    fun deriveP(targetFpr: Double): Int {
        val f = targetFpr.coerceIn(0.000001, 0.25)
        return ceil(ln(1.0 / f) / ln(2.0)).toInt().coerceAtLeast(1)
    }

    // Rough capacity estimate: expected bits per element ~= P + 2 (quotient unary ~ around 2 bits)
    fun estimateMaxElementsForSize(bytes: Int, p: Int): Int {
        val bits = (bytes * 8).coerceAtLeast(8)
        val per = (p + 2).coerceAtLeast(3)
        return (bits / per).coerceAtLeast(1)
    }

    private val sha256ThreadLocal = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    fun buildFilter(
        ids: List<ByteArray>, // 16-byte PacketId bytes
        maxBytes: Int,
        targetFpr: Double
    ): Params {
        val p = deriveP(targetFpr)
        val nCap = estimateMaxElementsForSize(maxBytes, p)
        var trimmedN = ids.size.coerceAtMost(nCap)

        // Precompute h64 once outside the trim loop so shrinking never re-hashes SHA-256.
        val hashes = LongArray(trimmedN) { idx -> h64(ids[idx]) }

        fun encodeForN(n: Int): Pair<Long, ByteArray> {
            val m = (n.toLong() shl p).coerceAtLeast(1L)
            if (n == 0) return m to ByteArray(0)
            val raw = LongArray(n) { idx ->
                val v = hashes[idx] % m
                if (v == 0L) 1L else v
            }
            raw.sort()
            // Deduplicate in-place on sorted LongArray (zero boxing)
            var uniqueCount = 0
            for (i in 0 until n) {
                if (uniqueCount == 0 || raw[i] != raw[uniqueCount - 1]) {
                    raw[uniqueCount++] = raw[i]
                }
            }
            return m to encode(raw, uniqueCount, p)
        }

        var (finalM, encoded) = encodeForN(trimmedN)

        // If estimate was too optimistic, trim until it fits
        while (encoded.size > maxBytes && trimmedN > 0) {
            trimmedN = (trimmedN * 9) / 10 // drop 10%
            val next = encodeForN(trimmedN)
            finalM = next.first
            encoded = next.second
        }

        return Params(p = p, m = finalM, data = encoded, includedCount = trimmedN)
    }

    fun decodeToSortedSet(p: Int, m: Long, data: ByteArray): LongArray {
        // p and m arrive off the wire. Reject out-of-range parameters rather
        // than decoding garbage: callers read the result as "peer has nothing"
        // and fall back to sending the data, which is the safe direction.
        // Matches the iOS guard in GCSFilter.decodeToSortedSet.
        if (p < 1 || p > MAX_P || m <= 1L) return LongArray(0)
        val values = ArrayList<Long>()
        val reader = BitReader(data)
        var acc = 0L
        val mask = (1L shl p) - 1L
        while (!reader.eof()) {
            // Read unary quotient (q ones terminated by zero)
            var q = 0L
            while (true) {
                val b = reader.readBit() ?: break
                if (b == 1) q++ else break
            }
            if (reader.lastWasEOF) break
            // Read remainder
            val r = reader.readBits(p) ?: break
            val x = (q shl p) + r + 1
            acc += x
            if (acc >= m) break // out of range safeguard
            values.add(acc)
        }
        return values.toLongArray()
    }

    fun mightContain(sortedValues: LongArray, id: ByteArray, m: Long): Boolean {
        val value = h64(id) % m
        return contains(sortedValues, if (value == 0L) 1L else value)
    }

    fun contains(sortedValues: LongArray, candidate: Long): Boolean {
        var lo = 0
        var hi = sortedValues.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val v = sortedValues[mid]
            if (v == candidate) return true
            if (v < candidate) lo = mid + 1 else hi = mid - 1
        }
        return false
    }

    internal fun h64(id16: ByteArray): Long {
        val md = sha256ThreadLocal.get()!!
        md.reset()
        md.update(id16)
        val d = md.digest()
        var x = 0L
        for (i in 0 until 8) {
            x = (x shl 8) or ((d[i].toLong() and 0xFF))
        }
        return x and 0x7fff_ffff_ffff_ffffL // positive
    }

    private fun encode(sorted: LongArray, count: Int, p: Int): ByteArray {
        val bw = BitWriter(initialCapacity = ((count * (p + 2)) ushr 3).coerceAtLeast(16))
        var prev = 0L
        val mask = (1L shl p) - 1L
        for (i in 0 until count) {
            val v = sorted[i]
            val delta = v - prev
            prev = v
            val x = delta
            val q = (x - 1) ushr p
            val r = (x - 1) and mask
            // unary q ones then a zero
            repeat(q.toInt()) { bw.writeBit(1) }
            bw.writeBit(0)
            // then P bits of r (MSB-first)
            bw.writeBits(r, p)
        }
        return bw.toByteArray()
    }

    // Simple MSB-first bit writer backed by a primitive ByteArray (zero Byte boxing)
    private class BitWriter(initialCapacity: Int = 64) {
        private var buf = ByteArray(initialCapacity)
        private var size = 0
        private var cur = 0
        private var nbits = 0

        private fun appendByte(b: Byte) {
            if (size == buf.size) {
                buf = buf.copyOf(buf.size shl 1)
            }
            buf[size++] = b
        }

        fun writeBit(bit: Int) {
            cur = (cur shl 1) or (bit and 1)
            nbits++
            if (nbits == 8) {
                appendByte(cur.toByte())
                cur = 0; nbits = 0
            }
        }
        fun writeBits(value: Long, count: Int) {
            if (count <= 0) return
            for (i in count - 1 downTo 0) {
                val bit = ((value ushr i) and 1L).toInt()
                writeBit(bit)
            }
        }
        fun toByteArray(): ByteArray {
            if (nbits > 0) {
                val rem = cur shl (8 - nbits)
                appendByte(rem.toByte())
                cur = 0; nbits = 0
            }
            return if (size == buf.size) buf else buf.copyOf(size)
        }
    }

    // Simple MSB-first bit reader
    private class BitReader(private val data: ByteArray) {
        private var i = 0
        private var nleft = 8
        private var cur = if (data.isNotEmpty()) (data[0].toInt() and 0xFF) else 0
        var lastWasEOF: Boolean = false
            private set
        fun eof() = i >= data.size
        fun readBit(): Int? {
            if (i >= data.size) { lastWasEOF = true; return null }
            val bit = (cur ushr 7) and 1
            cur = (cur shl 1) and 0xFF
            nleft--
            if (nleft == 0) {
                i++
                if (i < data.size) {
                    cur = data[i].toInt() and 0xFF
                    nleft = 8
                }
            }
            return bit
        }
        fun readBits(count: Int): Long? {
            var v = 0L
            for (k in 0 until count) {
                val b = readBit() ?: return null
                v = (v shl 1) or b.toLong()
            }
            return v
        }
    }
}

