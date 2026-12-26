package com.bitchat.android.model

import com.bitchat.android.protocol.sync.GCSFilter
import com.bitchat.android.protocol.sync.SyncDefaults
import com.bitchat.android.protocol.sync.SyncTypeFlags

/**
 * REQUEST_SYNC payload using GCS (Golomb-Coded Set) parameters.
 * TLV (type, length16, value), types:
 *  - 0x01: P (uint8) — Golomb-Rice parameter (1..GCSFilter.MAX_P)
 *  - 0x02: M (uint32, big-endian) — hash range (N * 2^P)
 *  - 0x03: data (opaque) — GR bitstream bytes
 *  - 0x04: types (little-endian bitfield) — requested MessageType flags
 *  - 0x05: sinceTimestamp (uint64, big-endian ms) — oldest non-announce packet covered by filter
 * Unknown TLVs (e.g. iOS 0x06 fragmentIdFilter) are skipped safely for forward compatibility.
 */
data class RequestSyncPacket(
    val p: Int,
    val m: Long,
    val data: ByteArray,
    val types: SyncTypeFlags? = null,
    val sinceTimestamp: ULong? = null
) {
    fun encode(): ByteArray {
        val out = ArrayList<Byte>()
        fun putTLV(t: Int, v: ByteArray) {
            out.add(t.toByte())
            val len = v.size
            out.add(((len ushr 8) and 0xFF).toByte())
            out.add((len and 0xFF).toByte())
            out.addAll(v.toList())
        }
        // P
        putTLV(0x01, byteArrayOf(p.toByte()))
        // M (uint32)
        val m32 = m.coerceAtMost(0xffff_ffffL)
        putTLV(
            0x02,
            byteArrayOf(
                ((m32 ushr 24) and 0xFF).toByte(),
                ((m32 ushr 16) and 0xFF).toByte(),
                ((m32 ushr 8) and 0xFF).toByte(),
                (m32 and 0xFF).toByte()
            )
        )
        // data
        putTLV(0x03, data)
        // types (optional)
        types?.encoded()?.let { putTLV(0x04, it) }
        // sinceTimestamp (optional uint64 big-endian)
        sinceTimestamp?.let { ts ->
            val raw = ts.toLong()
            putTLV(
                0x05,
                byteArrayOf(
                    ((raw ushr 56) and 0xFF).toByte(),
                    ((raw ushr 48) and 0xFF).toByte(),
                    ((raw ushr 40) and 0xFF).toByte(),
                    ((raw ushr 32) and 0xFF).toByte(),
                    ((raw ushr 24) and 0xFF).toByte(),
                    ((raw ushr 16) and 0xFF).toByte(),
                    ((raw ushr 8) and 0xFF).toByte(),
                    (raw and 0xFF).toByte()
                )
            )
        }
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RequestSyncPacket) return false
        return p == other.p &&
            m == other.m &&
            data.contentEquals(other.data) &&
            types == other.types &&
            sinceTimestamp == other.sinceTimestamp
    }

    override fun hashCode(): Int {
        var result = p
        result = 31 * result + m.hashCode()
        result = 31 * result + data.contentHashCode()
        result = 31 * result + (types?.hashCode() ?: 0)
        result = 31 * result + (sinceTimestamp?.hashCode() ?: 0)
        return result
    }

    companion object {
        // Receiver-side safety limit (configurable constant)
        const val MAX_ACCEPT_FILTER_BYTES: Int = SyncDefaults.MAX_ACCEPT_FILTER_BYTES

        fun decode(data: ByteArray): RequestSyncPacket? {
            var off = 0
            var p: Int? = null
            var m: Long? = null
            var payload: ByteArray? = null
            var types: SyncTypeFlags? = null
            var sinceTimestamp: ULong? = null

            while (off + 3 <= data.size) {
                val t = (data[off].toInt() and 0xFF); off += 1
                val len = ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF); off += 2
                if (off + len > data.size) return null
                val v = data.copyOfRange(off, off + len); off += len
                when (t) {
                    0x01 -> if (len == 1) p = (v[0].toInt() and 0xFF)
                    0x02 -> if (len == 4) {
                        val mm = ((v[0].toLong() and 0xFF) shl 24) or
                            ((v[1].toLong() and 0xFF) shl 16) or
                            ((v[2].toLong() and 0xFF) shl 8) or
                            (v[3].toLong() and 0xFF)
                        m = mm
                    }
                    0x03 -> {
                        if (v.size > MAX_ACCEPT_FILTER_BYTES) return null
                        payload = v
                    }
                    0x04 -> {
                        SyncTypeFlags.decode(v)?.let { types = it }
                    }
                    0x05 -> if (len == 8) {
                        var ts = 0UL
                        for (i in 0 until 8) {
                            ts = (ts shl 8) or (v[i].toULong() and 0xFFUL)
                        }
                        sinceTimestamp = ts
                    }
                    // Unknown TLVs (e.g. 0x06 fragmentIdFilter) are ignored safely.
                }
            }

            val pp = p ?: return null
            val mm = m ?: return null
            val dd = payload ?: return null
            if (pp !in 1..GCSFilter.MAX_P || mm <= 0L) return null
            return RequestSyncPacket(pp, mm, dd, types, sinceTimestamp)
        }
    }
}
