package com.bitchat.android.features.cashu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

class CashuTokenDecoderTest {
    @Test
    fun `v3 sums proofs and sanitizes display metadata`() {
        val token = v3Token(
            """{"token":[{"mint":"https://MINT.example.com/path","proofs":[{"amount":1},{"amount":4},{"amount":16}]}],"unit":"sat","memo":" lunch\n"}"""
        )

        val info = CashuTokenDecoder.decode(token, strict = true)

        assertEquals(21L, info?.amount)
        assertEquals("₿21", info?.displayAmount)
        assertEquals("mint.example.com", info?.mintHost)
        assertEquals("lunch", info?.memo)
    }

    @Test
    fun `display amount applies currency minor units without changing proof sum`() {
        val usd = CashuTokenDecoder.decode(
            v3Token("""{"token":[{"proofs":[{"amount":900},{"amount":1}]}],"unit":"usd"}"""),
            strict = true
        )
        val jpy = CashuTokenDecoder.decode(
            v3Token("""{"token":[{"proofs":[{"amount":901}]}],"unit":"jpy"}"""),
            strict = true
        )

        assertEquals(901L, usd?.amount)
        assertEquals("9.01 usd", usd?.displayAmount)
        assertEquals("901 jpy", jpy?.displayAmount)
    }

    @Test
    fun `display amount keeps units outside the currency table as integers`() {
        val minorUnits = mapOf("USD" to 2, "JPY" to 0)
        assertEquals("21 btc", CashuTokenDecoder.formatDisplayAmount(21, "btc", minorUnits))
        assertEquals("9.01 usd", CashuTokenDecoder.formatDisplayAmount(901, "usd", minorUnits))
        assertEquals("901 jpy", CashuTokenDecoder.formatDisplayAmount(901, "jpy", minorUnits))
    }

    @Test
    fun `bitcoin amounts use the bip 177 notation`() {
        assertEquals("₿21", CashuTokenDecoder.formatDisplayAmount(21, "sat"))
        assertEquals("₿10,000", CashuTokenDecoder.formatDisplayAmount(10_000, "sat"))
        assertEquals("₿100,000,000", CashuTokenDecoder.formatDisplayAmount(100_000_000, "SAT"))
        assertEquals("₿1,000", CashuTokenDecoder.formatDisplayAmount(1_000, null))
    }

    @Test
    fun `bitcoin units other than the base unit keep their name`() {
        assertEquals("21000 msat", CashuTokenDecoder.formatDisplayAmount(21_000, "msat"))
        assertEquals("1 btc", CashuTokenDecoder.formatDisplayAmount(1, "btc"))
    }

    @Test
    fun `bitcoin amounts look the same in every locale`() {
        val previous = Locale.getDefault()
        try {
            listOf("de", "ar-EG", "hi").forEach { tag ->
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals(tag, "₿10,000", CashuTokenDecoder.formatDisplayAmount(10_000, "sat"))
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `display amount does not assume decimals for custom units`() {
        val token = CashuTokenDecoder.decode(
            v3Token("""{"token":[{"proofs":[{"amount":901}]}],"unit":"usdc"}"""),
            strict = true
        )

        assertEquals("901 usdc", token?.displayAmount)
    }

    @Test
    fun `v4 definite length token decodes strictly`() {
        val token = validV4Token()

        val info = CashuTokenDecoder.decode(token, strict = true)

        assertEquals(21L, info?.amount)
        assertEquals("mint.example.com", info?.mintHost)
    }

    @Test
    fun `strict v4 rejects truncation junk and trailing data`() {
        val valid = validV4Token()
        val truncated = valid.dropLast(12)
        val junk = "cashuB" + "Q".repeat(40)
        val payloadWithTrailingGarbage = decodePayload(valid) + byteArrayOf(0)
        val trailing = "cashuB" + base64Url(payloadWithTrailingGarbage)

        assertNull(CashuTokenDecoder.decode(truncated, strict = true))
        assertNull(CashuTokenDecoder.decode(junk, strict = true))
        assertNull(CashuTokenDecoder.decode(trailing, strict = true))
        assertNotNull(CashuTokenDecoder.decode(junk))
    }

    @Test
    fun `v3 rejects a proof that repeats amount in both strict and display modes`() {
        val token = v3Token("""{"token":[{"proofs":[{"amount":1,"amount":4}]}]}""")

        assertNull(CashuTokenDecoder.decode(token, strict = true))
        assertNull(CashuTokenDecoder.decode(token))
    }

    @Test
    fun `v3 rejects unicode-escaped and duplicate object keys in strict and display modes`() {
        val payloads = listOf(
            """{"token":[{"proofs":[{"amount":1,"\u0061mount":4}]}]}""",
            """{"token":[{"proofs":[{"amount":1}],"proofs":[{"amount":4}]}]}""",
            """{"token":[{"mint":"https://a.example","mint":"https://b.example","proofs":[{"amount":1}]}]}""",
            """{"token":[{"proofs":[{"amount":1}]}],"unit":"sat","unit":"usd"}""",
            """{"token":[{"proofs":[{"amount":1}]}],"token":[{"proofs":[{"amount":2}]}]}"""
        )

        for (payload in payloads) {
            val token = v3Token(payload)
            assertNull("Expected strict mode to reject $payload", CashuTokenDecoder.decode(token, strict = true))
            assertNull("Expected display mode to reject $payload", CashuTokenDecoder.decode(token))
        }
    }

    @Test
    fun `v3 rejects multi-mint and mixed-mint tokens in strict and display modes`() {
        val spoofedPayloads = listOf(
            """{"token":[{"mint":"https://trusted.example","proofs":[{"amount":1}]},{"mint":"https://attacker.example","proofs":[{"amount":999999}]}]}""",
            """{"token":[{"mint":"https://trusted.example","proofs":[{"amount":1}]},{"proofs":[{"amount":999999}]}]}""",
            """{"token":[{"proofs":[{"amount":999999}]},{"mint":"https://trusted.example","proofs":[{"amount":1}]}]}""",
            """{"token":[{"mint":"https://mint.example/trusted","proofs":[{"amount":1}]},{"mint":"https://mint.example/fake","proofs":[{"amount":999999}]}]}""",
            """{"token":[{"mint":"https://mint.example:443","proofs":[{"amount":1}]},{"mint":"https://mint.example:3338","proofs":[{"amount":999999}]}]}""",
            """{"token":[{"mint":"http://mint.example","proofs":[{"amount":1}]},{"mint":"https://mint.example","proofs":[{"amount":999999}]}]}""",
            """{"token":[{"mint":"https://trusted.example@attacker.example","proofs":[{"amount":1}]}]}""",
            """{"token":[{"mint":"javascript://trusted.example/x","proofs":[{"amount":1}]}]}"""
        )

        for (payload in spoofedPayloads) {
            val token = v3Token(payload)
            assertNull("Expected strict mode to reject $payload", CashuTokenDecoder.decode(token, strict = true))
            assertNull("Expected display mode to reject $payload", CashuTokenDecoder.decode(token))
        }
    }

    @Test
    fun `v3 sums multiple entries for the same canonical mint and ignores proof-less mint spoofing`() {
        val sameMint = v3Token(
            """{"token":[{"mint":"https://MINT.example.com/","proofs":[{"amount":1}]},{"mint":"https://mint.example.com:443","proofs":[{"amount":4}]}]}"""
        )
        val sameMintInfo = CashuTokenDecoder.decode(sameMint, strict = true)
        assertEquals(5L, sameMintInfo?.amount)
        assertEquals("mint.example.com", sameMintInfo?.mintHost)

        val prooflessFirst = v3Token(
            """{"token":[{"mint":"https://trusted.example","proofs":[]},{"mint":"https://attacker.example","proofs":[{"amount":1000}]}]}"""
        )
        assertNull(CashuTokenDecoder.decode(prooflessFirst, strict = true))
        val displayInfo = CashuTokenDecoder.decode(prooflessFirst)
        assertEquals(1000L, displayInfo?.amount)
        assertEquals("attacker.example", displayInfo?.mintHost)
    }

    @Test
    fun `a long mint host keeps the end that says whose it is`() {
        val host = "mint.trusted.example." + "a".repeat(60) + ".attacker.example"
        val token = v3Token("""{"token":[{"mint":"https://$host","proofs":[{"amount":1}]}]}""")

        assertEquals(host, CashuTokenDecoder.decode(token, strict = true)?.mintHost)
        assertEquals(host, CashuTokenDecoder.decode(token)?.mintHost)
    }

    @Test
    fun `literal cashu mint identity contract vectors match strict and display decoding`() {
        val stream = requireNotNull(javaClass.getResourceAsStream("/contracts/cashu-mint-identity-v1.csv"))
        stream.bufferedReader().useLines { lines ->
            lines.drop(1).filter { it.isNotBlank() }.forEach { line ->
                val fields = line.split(',')
                val caseName = fields[0]
                val token = fields[1]
                val expectedAmount = fields[2].ifEmpty { null }?.toLong()
                val expectedHost = fields[3].ifEmpty { null }
                for (strict in listOf(true, false)) {
                    val info = CashuTokenDecoder.decode(token, strict = strict)
                    if (expectedAmount == null) {
                        assertNull("$caseName (strict=$strict)", info)
                    } else {
                        assertEquals("$caseName amount (strict=$strict)", expectedAmount, info?.amount)
                        assertEquals("$caseName host (strict=$strict)", expectedHost, info?.mintHost)
                    }
                }
            }
        }
    }

    @Test
    fun `strict v3 rejects malformed or proof-less token entries`() {
        val payloads = listOf(
            """{"token":[{"proofs":[{"amount":1}]},123]}""",
            """{"token":[{"proofs":[{"amount":1}]},{"mint":"https://mint.example.com"}]}""",
            """{"token":[{"proofs":[{"amount":1}]},{"proofs":[]}]}""",
            """{"token":[{"proofs":[{"amount":1}]},{"proofs":123}]}"""
        )

        for (payload in payloads) {
            val token = v3Token(payload)
            assertNull("Expected strict mode to reject $payload", CashuTokenDecoder.decode(token, strict = true))
            assertEquals(1L, CashuTokenDecoder.decode(token)?.amount)
        }
    }

    @Test
    fun `strict v4 rejects a token group that has no proofs`() {
        val validProof = cborMap("a" to cborUnsigned(1))
        val token = "cashuB" + base64Url(cborMap(
            "t" to cborArray(
                cborMap("p" to cborArray(validProof)),
                cborMap("i" to cborBytes(byteArrayOf(1, 2, 3)))
            )
        ))

        assertNull(CashuTokenDecoder.decode(token, strict = true))
        assertEquals(1L, CashuTokenDecoder.decode(token)?.amount)
    }

    @Test
    fun `strict v4 rejects non-array and empty p entries even beside a valid group`() {
        val validProof = cborMap("a" to cborUnsigned(1))
        val badGroups = listOf(
            cborMap("p" to cborUnsigned(123)),
            cborMap("p" to cborArray())
        )

        for (badGroup in badGroups) {
            val token = "cashuB" + base64Url(cborMap(
                "t" to cborArray(
                    cborMap("p" to cborArray(validProof)),
                    badGroup
                )
            ))
            assertNull(CashuTokenDecoder.decode(token, strict = true))
            assertEquals(1L, CashuTokenDecoder.decode(token)?.amount)
        }
    }

    @Test
    fun `strict decoding rejects missing nonpositive fractional and overflowing amounts`() {
        val values = listOf(
            """{"token":[{"proofs":[]}]}""",
            """{"token":[{"proofs":[{"amount":0}]}]}""",
            """{"token":[{"proofs":[{"amount":1.5}]}]}""",
            """{"token":[{"proofs":[{"amount":2100000000000000},{"amount":1}]}]}"""
        )

        values.forEach { assertNull(CashuTokenDecoder.decode(v3Token(it), strict = true)) }
    }

    @Test
    fun `extracts URI forms as bare deduplicated tokens with a cap`() {
        val first = v3Token("""{"token":[{"proofs":[{"amount":1}]}]}""")
        val second = v3Token("""{"token":[{"proofs":[{"amount":2}]}]}""")
        val text = "cashu:$first and cashu://$first then $second"

        assertEquals(listOf(first, second), CashuTokenDecoder.extractTokens(text, max = 2))
        assertEquals(first, CashuTokenDecoder.bareToken("cashu%3A$first"))
    }

    @Test
    fun `sentence punctuation is not included in extracted token`() {
        val token = v3Token("""{"token":[{"proofs":[{"amount":1}]}]}""")

        assertEquals(listOf(token), CashuTokenDecoder.extractTokens("Redeem $token."))
        assertNull(CashuTokenDecoder.bareToken("$token."))
    }

    @Test
    fun `oversized and deeply nested input fails closed`() {
        assertNull(CashuTokenDecoder.decode("cashuA" + "A".repeat(CashuTokenDecoder.MAX_TOKEN_LENGTH)))
        var nested = byteArrayOf(0)
        repeat(20) { nested = byteArrayOf(0x81.toByte()) + nested }
        assertNull(CashuTokenDecoder.decode("cashuB" + base64Url(nested), strict = true))
    }

    private fun v3Token(json: String): String =
        "cashuA" + base64Url(json.toByteArray(StandardCharsets.UTF_8))

    @Test
    fun `strict decoding does not hide invalid proofs behind a valid amount`() {
        for (amount in listOf("true", "1.5", "-1", "0", "2100000000000001", "\"1\"")) {
            val token = v3Token("""{"token":[{"proofs":[{"amount":1},{"amount":$amount}]}]}""")
            assertNull(CashuTokenDecoder.decode(token, strict = true))
            assertEquals(1L, CashuTokenDecoder.decode(token)?.amount)
        }
        val validProof = cborMap("a" to cborUnsigned(1))
        val invalidProofs = listOf(
            cborMap("a" to cborText("1")),
            cborMap("s" to cborText("synthetic-proof")),
            cborUnsigned(2)
        )
        for (invalidProof in invalidProofs) {
            val token = "cashuB" + base64Url(cborMap(
                "t" to cborArray(cborMap("p" to cborArray(validProof, invalidProof)))
            ))
            assertNull(CashuTokenDecoder.decode(token, strict = true))
            assertEquals(1L, CashuTokenDecoder.decode(token)?.amount)
        }
    }

    @Test
    fun `duplicate cbor fields cannot inflate the amount or replace metadata`() {
        val validProof = cborMap("a" to cborUnsigned(1))
        val group = cborMap("p" to cborArray(validProof))
        val duplicateProof = cborMap("a" to cborUnsigned(1), "a" to cborUnsigned(2))
        val payloads = listOf(
            cborMap("t" to cborArray(group), "t" to cborArray(group)),
            cborMap("t" to cborArray(cborMap("p" to cborArray(duplicateProof)))),
            cborMap("t" to cborArray(group), "u" to cborText("sat"), "u" to cborText("usd"))
        )
        for (payload in payloads) {
            val token = "cashuB" + base64Url(payload)
            assertNull(CashuTokenDecoder.decode(token, strict = true))
            assertNull(CashuTokenDecoder.decode(token)?.amount)
        }
    }

    @Test
    fun `v4 rejects invalid or non-text mint urls in strict and display modes`() {
        val proof = cborMap("a" to cborUnsigned(21))
        val group = cborMap("p" to cborArray(proof))
        val badMints = listOf(
            cborText("https://trusted.example@attacker.example"),
            cborText("javascript://trusted.example/x"),
            cborText("https://mint.example.com:99999"),
            cborUnsigned(123)
        )

        for (badMint in badMints) {
            val token = "cashuB" + base64Url(
                cborMap("m" to badMint, "d" to cborText("spoofed"), "t" to cborArray(group))
            )
            assertNull(CashuTokenDecoder.decode(token, strict = true))
            val displayInfo = CashuTokenDecoder.decode(token)
            assertNull(displayInfo?.amount)
            assertNull(displayInfo?.mintHost)
            assertNull(displayInfo?.memo)
        }
    }

    @Test
    fun `malformed utf8 is rejected instead of replaced in json and cbor`() {
        val json = """{"token":[{"proofs":[{"amount":1}]}],"memo":"""".toByteArray() +
            byteArrayOf(0xff.toByte()) + "\"}".toByteArray()
        val proof = cborMap("a" to cborUnsigned(1))
        val cbor = cborMap(
            "t" to cborArray(cborMap("p" to cborArray(proof))),
            "x" to byteArrayOf(0x61, 0xff.toByte())
        )
        assertNull(CashuTokenDecoder.decode("cashuA" + base64Url(json), strict = true))
        assertNull(CashuTokenDecoder.decode("cashuB" + base64Url(cbor), strict = true))
    }

    @Test
    fun `base64 padding must have the correct length`() {
        val token = v3Token("""{"token":[{"proofs":[{"amount":1}]}]}""")
        assertNull(CashuTokenDecoder.decode(token + "===", strict = true))
        val padding = "=".repeat((4 - (token.length - 6) % 4) % 4)
        assertEquals(1L, CashuTokenDecoder.decode(token + padding, strict = true)?.amount)
    }

    private fun validV4Token(): String {
        val proofs = listOf(1L, 4L, 16L).map { amount ->
            cborMap(
                "a" to cborUnsigned(amount),
                "s" to cborText("secret"),
                "c" to cborBytes(byteArrayOf(2, 0xab.toByte(), 0xcd.toByte()))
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
        return "cashuB" + base64Url(payload)
    }

    private fun cborUnsigned(value: Long) = cborHead(0, value)
    private fun cborText(value: String) =
        cborHead(3, value.toByteArray().size.toLong()) + value.toByteArray()
    private fun cborBytes(value: ByteArray) = cborHead(2, value.size.toLong()) + value
    private fun cborArray(vararg values: ByteArray) =
        cborHead(4, values.size.toLong()) + values.fold(byteArrayOf(), ByteArray::plus)
    private fun cborMap(vararg pairs: Pair<String, ByteArray>) =
        cborHead(5, pairs.size.toLong()) + pairs.fold(byteArrayOf()) { bytes, pair ->
            bytes + cborText(pair.first) + pair.second
        }

    private fun cborHead(major: Int, value: Long): ByteArray = when (value) {
        in 0..23 -> byteArrayOf(((major shl 5) or value.toInt()).toByte())
        in 24..255 -> byteArrayOf(((major shl 5) or 24).toByte(), value.toByte())
        else -> byteArrayOf(
            ((major shl 5) or 25).toByte(),
            (value ushr 8).toByte(),
            value.toByte()
        )
    }

    private fun decodePayload(token: String): ByteArray {
        val encoded = token.substring(6)
        return Base64.getUrlDecoder().decode(encoded + "=".repeat((4 - encoded.length % 4) % 4))
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
