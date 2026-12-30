package com.bitchat.android.identity

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.VerificationService.ScannedQR
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VerificationServiceTest {
    private lateinit var encryptionService: EncryptionService

    @Before
    fun setup() {
        val context: Context = ApplicationProvider.getApplicationContext()
        encryptionService = EncryptionService(context)
        VerificationService.configure(encryptionService)
    }

    @Test
    fun `freshness check rejects both stale and future-dated timestamps`() {
        assertEquals(0L, verificationTimestampSkewSeconds(1_700_000_000L, 1_700_000_000L))
        assertEquals(60L, verificationTimestampSkewSeconds(1_700_000_060L, 1_700_000_000L))
        assertEquals(3_600L, verificationTimestampSkewSeconds(1_700_000_000L, 1_700_003_600L))
    }

    @Test
    fun `fixed QR timestamp vectors preserve the five minute window`() {
        val now = 1_700_000_000L
        for ((timestamp, expectedSkew) in listOf(
            1_699_999_700L to 300L,
            1_700_000_300L to 300L,
            1_699_999_699L to 301L,
            1_700_000_301L to 301L
        )) {
            assertEquals(expectedSkew, verificationTimestampSkewSeconds(now, timestamp))
        }
    }

    @Test
    fun `extreme timestamp differences saturate instead of becoming fresh`() {
        assertEquals(Long.MAX_VALUE, verificationTimestampSkewSeconds(0, Long.MIN_VALUE))
        assertEquals(Long.MAX_VALUE, verificationTimestampSkewSeconds(Long.MIN_VALUE, 0))
        assertEquals(Long.MAX_VALUE, verificationTimestampSkewSeconds(Long.MAX_VALUE, Long.MIN_VALUE))
        assertEquals(Long.MAX_VALUE, verificationTimestampSkewSeconds(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(1L, verificationTimestampSkewSeconds(Long.MIN_VALUE, Long.MIN_VALUE + 1))
        assertEquals(1L, verificationTimestampSkewSeconds(Long.MAX_VALUE, Long.MAX_VALUE - 1))
    }

    @Test
    fun `readScannedQR rejects signed extreme timestamps`() {
        assertEquals(ScannedQR.Expired, VerificationService.readScannedQR(signedQr(Long.MIN_VALUE), maxAgeSeconds = 60))
        assertEquals(ScannedQR.Expired, VerificationService.readScannedQR(signedQr(Long.MAX_VALUE), maxAgeSeconds = 60))
    }

    @Test
    fun `readScannedQR accepts a freshly signed payload`() {
        val qr = VerificationService.buildMyQRString(nickname = "alice", npub = null)!!
        val scanned = VerificationService.readScannedQR(qr, maxAgeSeconds = 60)
        assertEquals("alice", (scanned as ScannedQR.Valid).qr.nickname)
    }

    @Test
    fun `readScannedQR calls a future-dated payload expired`() {
        val qr = signedQr(ts = (System.currentTimeMillis() / 1000L) + 3_600L)
        assertEquals(ScannedQR.Expired, VerificationService.readScannedQR(qr, maxAgeSeconds = 60))
    }

    @Test
    fun `readScannedQR calls an old payload expired`() {
        val qr = signedQr(ts = (System.currentTimeMillis() / 1000L) - 3_600L)
        assertEquals(ScannedQR.Expired, VerificationService.readScannedQR(qr, maxAgeSeconds = 60))
    }

    @Test
    fun `readScannedQR never calls a tampered payload expired or valid`() {
        val now = System.currentTimeMillis() / 1000L
        for (ts in listOf(now, now - 3_600L)) {
            val tampered = signedQr(ts).replace(Regex("nick=[^&]*"), "nick=mallory")
            assertEquals(ScannedQR.Invalid, VerificationService.readScannedQR(tampered, maxAgeSeconds = 60))
        }
    }

    @Test
    fun `readScannedQR rejects text that is not a verification code`() {
        for (text in listOf("", "hello", "https://example.com", "bitchat://verify", "bitchat://verify?v=1&noise=00")) {
            assertEquals(ScannedQR.Invalid, VerificationService.readScannedQR(text))
        }
    }

    @Test
    fun `parseVerifyChallenge rejects signed high-bit TLV lengths without throwing`() {
        assertNull(VerificationService.parseVerifyChallenge(byteArrayOf(0x01, 0x80.toByte(), 0x00)))
        assertNull(VerificationService.parseVerifyChallenge(byteArrayOf(0x01, 0xFF.toByte(), 0x00)))
        assertNull(
            VerificationService.parseVerifyChallenge(
                byteArrayOf(0x01, 0x02, 'a'.code.toByte(), 'b'.code.toByte(), 0x02, 0x80.toByte(), 0x00)
            )
        )
    }

    @Test
    fun `parseVerifyResponse rejects signed high-bit TLV lengths without throwing`() {
        assertNull(VerificationService.parseVerifyResponse(byteArrayOf(0x01, 0x80.toByte(), 0x00)))
        assertNull(
            VerificationService.parseVerifyResponse(
                byteArrayOf(0x01, 0x02, 'a'.code.toByte(), 'b'.code.toByte(), 0x02, 0x80.toByte())
            )
        )
        assertNull(
            VerificationService.parseVerifyResponse(
                byteArrayOf(
                    0x01, 0x02, 'a'.code.toByte(), 'b'.code.toByte(),
                    0x02, 0x01, 0x42,
                    0x03, 0x80.toByte(), 0x00
                )
            )
        )
        assertNull(
            VerificationService.parseVerifyResponse(
                byteArrayOf(
                    0x01, 0x02, 'a'.code.toByte(), 'b'.code.toByte(),
                    0x02, 0x01, 0x42,
                    0x03, 0xFF.toByte()
                )
            )
        )
    }

    @Test
    fun `verify TLV parsers decode valid lengths from 128 to 255 bytes`() {
        val noise128 = "a".repeat(128)
        val nonce255 = ByteArray(255) { (it and 0xFF).toByte() }
        val challenge = VerificationService.buildVerifyChallenge(noise128, nonce255)
        val parsedChallenge = VerificationService.parseVerifyChallenge(challenge)
        assertNotNull(parsedChallenge)
        assertEquals(noise128, parsedChallenge!!.first)
        assertArrayEquals(nonce255, parsedChallenge.second)

        val sig255 = ByteArray(255) { ((it * 3) and 0xFF).toByte() }
        val response = challenge + byteArrayOf(0x03, 0xFF.toByte()) + sig255
        val parsedResponse = VerificationService.parseVerifyResponse(response)
        assertNotNull(parsedResponse)
        assertEquals(noise128, parsedResponse!!.noiseKeyHex)
        assertArrayEquals(nonce255, parsedResponse.nonceA)
        assertArrayEquals(sig255, parsedResponse.signature)
    }

    @Test
    fun `fixed verification TLV vectors enforce unsigned lengths and expected types`() {
        val challenge = VerificationService.parseVerifyChallenge("0104616263640202cafe".dataFromHexString()!!)
        assertNotNull(challenge)
        assertEquals("abcd", challenge!!.first)
        assertArrayEquals("cafe".dataFromHexString()!!, challenge.second)

        val response = VerificationService.parseVerifyResponse("0104616263640202cafe0303010203".dataFromHexString()!!)
        assertNotNull(response)
        assertEquals("abcd", response!!.noiseKeyHex)
        assertArrayEquals("cafe".dataFromHexString()!!, response.nonceA)
        assertArrayEquals("010203".dataFromHexString()!!, response.signature)

        assertNull(VerificationService.parseVerifyChallenge("01046162".dataFromHexString()!!))
        assertNull(VerificationService.parseVerifyChallenge("0204616263640202cafe".dataFromHexString()!!))
        assertNull(VerificationService.parseVerifyResponse("0104616263640202cafe".dataFromHexString()!!))
        assertNull(VerificationService.parseVerifyChallenge("018000".dataFromHexString()!!))
        assertNull(VerificationService.parseVerifyResponse("018000".dataFromHexString()!!))
    }

    private fun signedQr(ts: Long): String {
        val noise = encryptionService.getStaticPublicKey()!!.joinToString("") { "%02x".format(it) }
        val sign = encryptionService.getSigningPublicKey()!!.joinToString("") { "%02x".format(it) }
        val payload = VerificationService.VerificationQR(
            v = 1,
            noiseKeyHex = noise,
            signKeyHex = sign,
            npub = null,
            nickname = "future-alice",
            ts = ts,
            nonceB64 = "AAAAAAAAAAAAAAAAAAAAAA",
            sigHex = ""
        )
        val signature = encryptionService.signData(payload.canonicalBytes())!!
        return payload.copy(sigHex = signature.hexEncodedString()).toUrlString()
    }
}
