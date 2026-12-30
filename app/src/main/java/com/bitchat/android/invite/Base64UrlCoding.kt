package com.bitchat.android.invite

/**
 * Unpadded Base64URL codec matching iOS `Base64URLCoding`.
 *
 * Encodes with `-` and `_` without `=` padding. Decoding accepts unpadded or `=`-padded
 * Base64URL (and `+`/`/` for legacy compatibility) while rejecting whitespace, invalid
 * lengths (`len % 4 == 1`), and any character outside the Base64 alphabet.
 */
object Base64UrlCoding {
    private val ENCODE_TABLE =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toByteArray(Charsets.US_ASCII)

    private val DECODE_TABLE = IntArray(256) { -1 }.apply {
        for (i in ENCODE_TABLE.indices) {
            this[ENCODE_TABLE[i].toInt() and 0xFF] = i
        }
        this['+'.code] = 62
        this['/'.code] = 63
    }

    fun encode(data: ByteArray): String {
        val count = data.size
        if (count == 0) return ""
        val outLen = ((count + 2) / 3) * 4 - ((3 - (count % 3)) % 3)
        val dst = ByteArray(outLen)
        var i = 0
        var o = 0
        val fullTriples = count - (count % 3)
        while (i < fullTriples) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = data[i + 1].toInt() and 0xFF
            val b2 = data[i + 2].toInt() and 0xFF
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            dst[o] = ENCODE_TABLE[(triple ushr 18) and 0x3F]
            dst[o + 1] = ENCODE_TABLE[(triple ushr 12) and 0x3F]
            dst[o + 2] = ENCODE_TABLE[(triple ushr 6) and 0x3F]
            dst[o + 3] = ENCODE_TABLE[triple and 0x3F]
            i += 3
            o += 4
        }
        val rem = count - fullTriples
        if (rem == 1) {
            val b0 = data[i].toInt() and 0xFF
            dst[o] = ENCODE_TABLE[b0 ushr 2]
            dst[o + 1] = ENCODE_TABLE[(b0 and 0x03) shl 4]
        } else if (rem == 2) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = data[i + 1].toInt() and 0xFF
            dst[o] = ENCODE_TABLE[b0 ushr 2]
            dst[o + 1] = ENCODE_TABLE[((b0 and 0x03) shl 4) or (b1 ushr 4)]
            dst[o + 2] = ENCODE_TABLE[(b1 and 0x0F) shl 2]
        }
        return String(dst, Charsets.US_ASCII)
    }

    fun decode(raw: String): ByteArray? {
        for (ch in raw) {
            if (ch.code > 0x7F) return null
        }
        val src = raw.toByteArray(Charsets.US_ASCII)
        var len = src.size
        while (len > 0 && src[len - 1] == '='.code.toByte()) {
            len--
        }
        if (len == 0) return ByteArray(0)
        val rem = len and 3
        if (rem == 1) return null
        val outLen = (len ushr 2) * 3 + if (rem == 0) 0 else rem - 1
        val dst = ByteArray(outLen)

        var i = 0
        var o = 0
        val fullQuads = len - rem
        while (i < fullQuads) {
            val v0 = DECODE_TABLE[src[i].toInt() and 0xFF]
            val v1 = DECODE_TABLE[src[i + 1].toInt() and 0xFF]
            val v2 = DECODE_TABLE[src[i + 2].toInt() and 0xFF]
            val v3 = DECODE_TABLE[src[i + 3].toInt() and 0xFF]
            if ((v0 or v1 or v2 or v3) < 0) return null
            dst[o] = ((v0 shl 2) or (v1 ushr 4)).toByte()
            dst[o + 1] = ((v1 shl 4) or (v2 ushr 2)).toByte()
            dst[o + 2] = ((v2 shl 6) or v3).toByte()
            i += 4
            o += 3
        }
        if (rem == 2) {
            val v0 = DECODE_TABLE[src[i].toInt() and 0xFF]
            val v1 = DECODE_TABLE[src[i + 1].toInt() and 0xFF]
            if ((v0 or v1) < 0) return null
            dst[o] = ((v0 shl 2) or (v1 ushr 4)).toByte()
        } else if (rem == 3) {
            val v0 = DECODE_TABLE[src[i].toInt() and 0xFF]
            val v1 = DECODE_TABLE[src[i + 1].toInt() and 0xFF]
            val v2 = DECODE_TABLE[src[i + 2].toInt() and 0xFF]
            if ((v0 or v1 or v2) < 0) return null
            dst[o] = ((v0 shl 2) or (v1 ushr 4)).toByte()
            dst[o + 1] = ((v1 shl 4) or (v2 ushr 2)).toByte()
        }
        return dst
    }
}
