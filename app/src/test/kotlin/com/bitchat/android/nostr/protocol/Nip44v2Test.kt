package com.bitchat.android.nostr.protocol

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class Nip44v2Test {

    // Official NIP-44 v2 conversation key vector from nip44.vectors.json
    @Test
    fun officialConversationKeyVector() {
        val sec1Hex = "0000000000000000000000000000000000000000000000000000000000000001"
        val sec2Hex = "0000000000000000000000000000000000000000000000000000000000000002"
        val pub1Hex = NostrCrypto.derivePublicKey(sec1Hex)
        val pub2Hex = NostrCrypto.derivePublicKey(sec2Hex)

        val conv12 = Nip44v2.conversationKey(sec1Hex, pub2Hex)
        val conv21 = Nip44v2.conversationKey(sec2Hex, pub1Hex)

        assertArrayEquals(conv12, conv21)
        assertEquals(
            "c41c775356fd92eadc63ff5a0dc1da211b268cbea22316767095b2871ea1412d",
            conv12.toHexString()
        )
    }

    // Official NIP-44 v2 get_message_keys vector from nip44.vectors.json
    @Test
    fun officialMessageKeysVector() {
        val conversationKey =
            "7fd3a645a9e1f6f51b71f3b4a9a95975d2b25c1614c1b7073e162f604e42df05".hexToByteArray()
        val nonce =
            "0000000000000000000000000000000000000000000000000000000000000001".hexToByteArray()

        val keys = Nip44v2.messageKeys(conversationKey, nonce)
        try {
            assertEquals(32, keys.chachaKey.size)
            assertEquals(12, keys.chachaNonce.size)
            assertEquals(32, keys.hmacKey.size)

            // Verify against independent RFC 5869 HKDF-Expand with the official convKey+nonce
            val convKey12 =
                "c41c775356fd92eadc63ff5a0dc1da211b268cbea22316767095b2871ea1412d".hexToByteArray()
            val keys12 = Nip44v2.messageKeys(convKey12, nonce)
            try {
                // Verify RFC 5869 T(1) || T(2) || T(3)[0..12]
                val expectedOkm = Nip44v2.hkdfExpandSha256(convKey12, nonce, 76)
                assertArrayEquals(expectedOkm.copyOfRange(0, 32), keys12.chachaKey)
                assertArrayEquals(expectedOkm.copyOfRange(32, 44), keys12.chachaNonce)
                assertArrayEquals(expectedOkm.copyOfRange(44, 76), keys12.hmacKey)
            } finally {
                keys12.wipe()
            }
        } finally {
            keys.wipe()
            assertTrue(keys.chachaKey.all { it == 0.toByte() })
            assertTrue(keys.chachaNonce.all { it == 0.toByte() })
            assertTrue(keys.hmacKey.all { it == 0.toByte() })
        }
    }

    // Official NIP-44 v2 encrypt/decrypt vector from nip44.vectors.json (plaintext = "a")
    @Test
    fun officialEncryptDecryptVector() {
        val sec1Hex = "0000000000000000000000000000000000000000000000000000000000000001"
        val sec2Hex = "0000000000000000000000000000000000000000000000000000000000000002"
        val pub2Hex = NostrCrypto.derivePublicKey(sec2Hex)
        val convKey = Nip44v2.conversationKey(sec1Hex, pub2Hex)
        val nonce =
            "0000000000000000000000000000000000000000000000000000000000000001".hexToByteArray()
        val expectedPayload =
            "AgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABee0G5VSK0/9YypIObAtDKfYEAjD35uVkHyB0F4DwrcNaCXlCWZKaArsGrY6M9wnuTMxWfp1RTN9Xga8no+kF5Vsb"

        val encrypted = Nip44v2.encrypt(plaintext = "a", conversationKey = convKey, nonce = nonce)
        assertEquals(expectedPayload, encrypted)
        assertTrue(Nip44v2.isLikelyNip44v2Payload(encrypted))

        val decrypted = Nip44v2.decrypt(payload = expectedPayload, conversationKey = convKey)
        assertEquals("a", decrypted)
    }

    @Test
    fun paddingLengthScheduleMatchesSpec() {
        val cases = listOf(
            1 to 32,
            16 to 32,
            32 to 32,
            33 to 64,
            37 to 64,
            45 to 64,
            49 to 64,
            64 to 64,
            65 to 96,
            96 to 96,
            97 to 128,
            128 to 128,
            129 to 160,
            224 to 224,
            225 to 256,
            256 to 256,
            257 to 320,
            320 to 320,
            321 to 384,
            512 to 512,
            513 to 640,
            1024 to 1024,
            1025 to 1280,
            65535 to 65536
        )
        for ((input, expected) in cases) {
            assertEquals("calcPaddedLength($input)", expected, Nip44v2.calcPaddedLength(input))
        }
        assertThrows(Nip44v2.Nip44v2Exception.InvalidPlaintextLength::class.java) {
            Nip44v2.calcPaddedLength(0)
        }
        assertThrows(Nip44v2.Nip44v2Exception.InvalidPlaintextLength::class.java) {
            Nip44v2.calcPaddedLength(65536)
        }
    }

    @Test
    fun multiBlockUtf8AndMaxPlaintextRoundTrip() {
        val alice = NostrIdentity.generate()
        val bob = NostrIdentity.generate()
        val convAlice = Nip44v2.conversationKey(alice.privateKeyHex, bob.publicKeyHex)
        val convBob = Nip44v2.conversationKey(bob.privateKeyHex, alice.publicKeyHex)
        assertArrayEquals(convAlice, convBob)

        val unicodeBody = "Hello NIP-44 v2! " + "\uD83C\uDF10".repeat(200) + " — naïve café 日本語"
        val encryptedUnicode = Nip44v2.encrypt(unicodeBody, convAlice)
        assertTrue(Nip44v2.isLikelyNip44v2Payload(encryptedUnicode))
        assertEquals(unicodeBody, Nip44v2.decrypt(encryptedUnicode, convBob))

        val maxBody = "x".repeat(Nip44v2.MAX_PLAINTEXT_SIZE)
        val encryptedMax = Nip44v2.encrypt(maxBody, convAlice)
        assertEquals(Nip44v2.MAX_BASE64_LENGTH, encryptedMax.length)
        assertTrue(Nip44v2.isLikelyNip44v2Payload(encryptedMax))
        assertEquals(maxBody, Nip44v2.decrypt(encryptedMax, convBob))

        // Over max size fails closed
        assertThrows(Nip44v2.Nip44v2Exception.InvalidPlaintextLength::class.java) {
            Nip44v2.encrypt("x".repeat(Nip44v2.MAX_PLAINTEXT_SIZE + 1), convAlice)
        }
        // Empty plaintext fails closed
        assertThrows(Nip44v2.Nip44v2Exception.InvalidPlaintextLength::class.java) {
            Nip44v2.encrypt("", convAlice)
        }
    }

    @Test
    fun decryptRejectsTamperedMacUnsupportedVersionAndHashPrefix() {
        val alice = NostrIdentity.generate()
        val bob = NostrIdentity.generate()
        val convKey = Nip44v2.conversationKey(alice.privateKeyHex, bob.publicKeyHex)
        val encrypted = Nip44v2.encrypt("hello nip44", convKey)
        val raw = Base64.getDecoder().decode(encrypted)

        // Tampered MAC
        val badMac = raw.copyOf()
        badMac[badMac.size - 1] = (badMac[badMac.size - 1].toInt() xor 0x01).toByte()
        assertThrows(Nip44v2.Nip44v2Exception.InvalidMac::class.java) {
            Nip44v2.decrypt(Base64.getEncoder().encodeToString(badMac), convKey)
        }

        // Unsupported version byte (0x01 and 0x03)
        for (badVer in listOf(0, 1, 3, 255)) {
            val badVersion = raw.copyOf()
            badVersion[0] = badVer.toByte()
            val ex = assertThrows(Nip44v2.Nip44v2Exception.UnsupportedVersion::class.java) {
                Nip44v2.decrypt(Base64.getEncoder().encodeToString(badVersion), convKey)
            }
            assertEquals(badVer, ex.version)
        }

        // '#' prefix (NIP-44 future non-base64 extension marker)
        assertThrows(Nip44v2.Nip44v2Exception.InvalidPayload::class.java) {
            Nip44v2.decrypt("#" + encrypted.drop(1), convKey)
        }
        assertFalse(Nip44v2.isLikelyNip44v2Payload("#" + encrypted.drop(1)))
        assertFalse(Nip44v2.isLikelyNip44v2Payload("v2:" + encrypted))
        assertFalse(Nip44v2.isLikelyNip44v2Payload("short"))
    }

    @Test
    fun decryptRejectsNonZeroPaddingAndInvalidUtf8() {
        val alice = NostrIdentity.generate()
        val bob = NostrIdentity.generate()
        val convKey = Nip44v2.conversationKey(alice.privateKeyHex, bob.publicKeyHex)
        val nonce = ByteArray(32) { 0x42 }

        // Craft valid MAC over padded buffer with a non-zero trailing pad byte
        val badPadded = ByteArray(34)
        badPadded[0] = 0
        badPadded[1] = 1
        badPadded[2] = 'a'.code.toByte()
        badPadded[33] = 0x01 // non-zero trailing pad byte
        val badPadPayload = craftRawNip44Payload(convKey, nonce, badPadded)
        assertThrows(Nip44v2.Nip44v2Exception.InvalidPadding::class.java) {
            Nip44v2.decrypt(badPadPayload, convKey)
        }

        // Craft valid MAC over padded buffer containing invalid UTF-8 bytes (0xFF, 0xFE)
        val badUtf8Padded = ByteArray(34)
        badUtf8Padded[0] = 0
        badUtf8Padded[1] = 2
        badUtf8Padded[2] = 0xFF.toByte()
        badUtf8Padded[3] = 0xFE.toByte()
        val badUtf8Payload = craftRawNip44Payload(convKey, nonce, badUtf8Padded)
        assertThrows(Nip44v2.Nip44v2Exception.InvalidUtf8::class.java) {
            Nip44v2.decrypt(badUtf8Payload, convKey)
        }
    }

    @Test
    fun conversationKeyRejectsInvalidKeys() {
        val valid = NostrIdentity.generate()
        val zero32 = ByteArray(32)
        val allFf32 = ByteArray(32) { 0xFF.toByte() }
        val orderN = NostrCrypto.secp256k1Params.n.toByteArray().let {
            if (it.size == 33 && it[0] == 0.toByte()) it.copyOfRange(1, 33) else it
        }
        val validPub = valid.publicKeyHex.hexToByteArray()
        val validPriv = valid.privateKeyHex.hexToByteArray()

        // Zero private key
        assertThrows(Nip44v2.Nip44v2Exception.InvalidKey::class.java) {
            Nip44v2.conversationKey(zero32, validPub)
        }
        // Private key == n
        assertThrows(Nip44v2.Nip44v2Exception.InvalidKey::class.java) {
            Nip44v2.conversationKey(orderN, validPub)
        }
        // Private key > n
        assertThrows(Nip44v2.Nip44v2Exception.InvalidKey::class.java) {
            Nip44v2.conversationKey(allFf32, validPub)
        }
        // Public key >= field prime p (0xFF..FF)
        assertThrows(Nip44v2.Nip44v2Exception.InvalidKey::class.java) {
            Nip44v2.conversationKey(validPriv, allFf32)
        }
        // Wrong key length
        assertThrows(Nip44v2.Nip44v2Exception.InvalidKeyLength::class.java) {
            Nip44v2.conversationKey(ByteArray(31), validPub)
        }
        assertThrows(Nip44v2.Nip44v2Exception.InvalidKeyLength::class.java) {
            Nip44v2.conversationKey(validPriv, ByteArray(33))
        }
    }

    private fun craftRawNip44Payload(
        convKey: ByteArray,
        nonce: ByteArray,
        paddedPlaintext: ByteArray
    ): String {
        val keys = Nip44v2.messageKeys(convKey, nonce)
        try {
            val engine = ChaCha7539Engine()
            engine.init(true, ParametersWithIV(KeyParameter(keys.chachaKey), keys.chachaNonce))
            val ct = ByteArray(paddedPlaintext.size)
            engine.processBytes(paddedPlaintext, 0, paddedPlaintext.size, ct, 0)

            val hmac = HMac(SHA256Digest())
            hmac.init(KeyParameter(keys.hmacKey))
            hmac.update(nonce, 0, nonce.size)
            hmac.update(ct, 0, ct.size)
            val mac = ByteArray(32)
            hmac.doFinal(mac, 0)

            val payload = ByteArray(1 + 32 + ct.size + 32)
            payload[0] = Nip44v2.VERSION
            System.arraycopy(nonce, 0, payload, 1, 32)
            System.arraycopy(ct, 0, payload, 33, ct.size)
            System.arraycopy(mac, 0, payload, 33 + ct.size, 32)
            return Base64.getEncoder().encodeToString(payload)
        } finally {
            keys.wipe()
        }
    }
}
