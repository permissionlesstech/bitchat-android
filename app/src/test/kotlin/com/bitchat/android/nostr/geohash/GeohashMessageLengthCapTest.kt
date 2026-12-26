package com.bitchat.android.nostr.geohash

import com.bitchat.android.features.cashu.CashuTokenDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class GeohashMessageLengthCapTest {

    @Test
    fun leavesShortMessagesUntouched() {
        val shortMsg = "hello geohash"
        assertEquals(shortMsg, GeohashMessageHandler.capGeohashContent(shortMsg))
    }

    @Test
    fun capsOversizedSpamMessages() {
        val huge = "a".repeat(GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS + 500)
        val capped = GeohashMessageHandler.capGeohashContent(huge)
        assertEquals(GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS + 1, capped.length)
        assertEquals("…", capped.takeLast(1))
    }

    @Test
    fun preservesValidOversizedCashuV3Token() {
        val proofs = (1..80).joinToString(",") {
            """{"id":"00ad268c4d1f5826","amount":1,"secret":"sec-$it-${"x".repeat(40)}","C":"${"0".repeat(66)}"}"""
        }
        val json = """{"token":[{"mint":"https://mint.example.com","proofs":[$proofs]}],"unit":"sat"}"""
        val token = "cashuA" + base64Url(json.toByteArray(StandardCharsets.UTF_8))
        assertTrue("fixture token must exceed cap", token.length > GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS)
        assertTrue(token.length <= CashuTokenDecoder.MAX_TOKEN_LENGTH)

        assertEquals(token, GeohashMessageHandler.capGeohashContent(token))
    }

    @Test
    fun preservesValidOversizedCashuV4Token() {
        val proofs = (1..80).map { index ->
            cborMap(
                "a" to cborUnsigned(1L),
                "s" to cborText("secret-$index-${"y".repeat(32)}"),
                "c" to cborBytes(ByteArray(33) { 0x02 })
            )
        }
        val payload = cborMap(
            "m" to cborText("https://mint.example.com"),
            "u" to cborText("sat"),
            "t" to cborArray(
                cborMap(
                    "i" to cborBytes(byteArrayOf(0, 0xad.toByte(), 0x26, 0x8c.toByte())),
                    "p" to cborArray(*proofs.toTypedArray())
                )
            )
        )
        val token = "cashuB" + base64Url(payload)
        assertTrue("fixture v4 token must exceed cap", token.length > GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS)
        assertTrue(token.length <= CashuTokenDecoder.MAX_TOKEN_LENGTH)

        assertEquals(token, GeohashMessageHandler.capGeohashContent(token))
    }

    @Test
    fun truncatesSpoofedCashuPrefixSpam() {
        val spoofedV4 = "cashuB" + "A".repeat(20_000)
        val cappedV4 = GeohashMessageHandler.capGeohashContent(spoofedV4)
        assertEquals(GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS + 1, cappedV4.length)
        assertEquals("…", cappedV4.takeLast(1))

        val spoofedV3 = "cashuA" + "A".repeat(20_000)
        val cappedV3 = GeohashMessageHandler.capGeohashContent(spoofedV3)
        assertEquals(GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS + 1, cappedV3.length)
        assertEquals("…", cappedV3.takeLast(1))

        val zeroAmountProofs = (1..80).joinToString(",") {
            """{"amount":0,"secret":"${"z".repeat(50)}"}"""
        }
        val zeroAmountV3 = "cashuA" + base64Url(
            """{"token":[{"mint":"https://mint.example.com","proofs":[$zeroAmountProofs]}]}"""
                .toByteArray(StandardCharsets.UTF_8)
        )
        assertTrue(zeroAmountV3.length > GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS)
        val cappedZero = GeohashMessageHandler.capGeohashContent(zeroAmountV3)
        assertEquals(GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS + 1, cappedZero.length)
        assertEquals("…", cappedZero.takeLast(1))
    }

    @Test
    fun truncationDoesNotSplitSurrogatePairAtBoundary() {
        val emoji = "\uD83D\uDE00" // 😀 (2 UTF-16 code units)
        val prefix = "a".repeat(GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS - 1)
        val splitAtBoundary = prefix + emoji + "tail"

        val capped = GeohashMessageHandler.capGeohashContent(splitAtBoundary)
        assertEquals(prefix + "…", capped)
        assertFalse(Character.isHighSurrogate(capped[capped.length - 2]))

        // Emoji that ends cleanly at MAX_GEOHASH_MESSAGE_CHARS is kept whole.
        val fitsPrefix = "a".repeat(GeohashMessageHandler.MAX_GEOHASH_MESSAGE_CHARS - 2)
        val intact = fitsPrefix + emoji + "tail"
        val cappedIntact = GeohashMessageHandler.capGeohashContent(intact)
        assertEquals(fitsPrefix + emoji + "…", cappedIntact)
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun cborUnsigned(value: Long): ByteArray = cborHead(0, value)

    private fun cborText(value: String): ByteArray {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        return cborHead(3, bytes.size.toLong()) + bytes
    }

    private fun cborBytes(value: ByteArray): ByteArray =
        cborHead(2, value.size.toLong()) + value

    private fun cborArray(vararg values: ByteArray): ByteArray =
        cborHead(4, values.size.toLong()) + values.fold(ByteArray(0)) { acc, b -> acc + b }

    private fun cborMap(vararg entries: Pair<String, ByteArray>): ByteArray =
        cborHead(5, entries.size.toLong()) + entries.fold(ByteArray(0)) { acc, (k, v) ->
            acc + cborText(k) + v
        }

    private fun cborHead(major: Int, value: Long): ByteArray {
        val prefix = major shl 5
        return when {
            value < 24 -> byteArrayOf((prefix or value.toInt()).toByte())
            value < 256 -> byteArrayOf((prefix or 24).toByte(), value.toByte())
            value < 65536 -> byteArrayOf(
                (prefix or 25).toByte(),
                (value ushr 8).toByte(),
                value.toByte()
            )
            else -> byteArrayOf(
                (prefix or 26).toByte(),
                (value ushr 24).toByte(),
                (value ushr 16).toByte(),
                (value ushr 8).toByte(),
                value.toByte()
            )
        }
    }
}
