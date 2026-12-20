package com.bitchat.android.util

private val HEX_CHARS = charArrayOf(
    '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
)

/**
 * Extension function to convert a ByteArray to a lowercase hexadecimal string
 * without per-byte Formatter allocations.
 */
fun ByteArray.toHexString(): String = toHexString(size)

fun ByteArray.hexSlice(start: Int, endExclusive: Int): String {
    val count = endExclusive - start
    if (count <= 0) return ""
    val out = CharArray(count * 2)
    var j = 0
    for (i in start until endExclusive) {
        val v = this[i].toInt() and 0xFF
        out[j++] = HEX_CHARS[v ushr 4]
        out[j++] = HEX_CHARS[v and 0x0F]
    }
    return String(out)
}

fun ByteArray.toHexString(maxBytes: Int): String {
    val count = minOf(size, maxBytes)
    if (count <= 0) return ""
    val out = CharArray(count * 2)
    var j = 0
    for (i in 0 until count) {
        val v = this[i].toInt() and 0xFF
        out[j++] = HEX_CHARS[v ushr 4]
        out[j++] = HEX_CHARS[v and 0x0F]
    }
    return String(out)
}

/**
 * Decode a single ASCII hexadecimal digit into 0..15, or -1 if invalid.
 * Callers preserve their own invalid-character policy on negative values.
 */
fun hexNibbleOrNegative(c: Char): Int = when (c) {
    in '0'..'9' -> c.code - '0'.code
    in 'a'..'f' -> c.code - 'a'.code + 10
    in 'A'..'F' -> c.code - 'A'.code + 10
    else -> -1
}

/**
 * Convert a hex string peer ID to 8-byte binary representation (matching iOS behavior).
 */
fun hexPeerIdToByteArray(hexString: String): ByteArray {
    val result = ByteArray(8)
    val len = hexString.length
    var pos = 0
    var index = 0

    while (pos + 1 < len && index < 8) {
        val hi = hexNibbleOrNegative(hexString[pos])
        val lo = hexNibbleOrNegative(hexString[pos + 1])
        if (hi >= 0 && lo >= 0) {
            result[index] = ((hi shl 4) or lo).toByte()
        }
        pos += 2
        index++
    }
    return result
}
