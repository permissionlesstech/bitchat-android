package com.bitchat.android.nostr.protocol

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Spec-compliant NIP-44 v2 authenticated encryption for Nostr interoperability
 * (Damus, Amethyst, Primal, 0xchat, and standard NIP-17/NIP-59 clients).
 *
 * Reference: https://github.com/nostr-protocol/nips/blob/master/44.md
 */
object Nip44v2 {

    sealed class Nip44v2Exception(message: String, cause: Throwable? = null) :
        IllegalArgumentException(message, cause) {
        class InvalidKeyLength(message: String = "Key must be 32 bytes") : Nip44v2Exception(message)
        class InvalidKey(message: String = "Invalid secp256k1 key") : Nip44v2Exception(message)
        class InvalidNonceLength(message: String = "Nonce must be 32 bytes") : Nip44v2Exception(message)
        class InvalidPlaintextLength(message: String = "Plaintext length out of NIP-44 bounds") :
            Nip44v2Exception(message)
        class UnsupportedVersion(val version: Int) :
            Nip44v2Exception("Unsupported NIP-44 version: $version")
        class InvalidPayload(message: String = "Invalid NIP-44 payload") : Nip44v2Exception(message)
        class InvalidMac(message: String = "Invalid NIP-44 MAC") : Nip44v2Exception(message)
        class InvalidPadding(message: String = "Invalid NIP-44 padding") : Nip44v2Exception(message)
        class InvalidUtf8(cause: Throwable? = null) : Nip44v2Exception("Invalid UTF-8 plaintext", cause)
    }

    /** Per-message expanded NIP-44 v2 key material. Call [wipe] in a `finally` block. */
    class MessageKeys(
        val chachaKey: ByteArray,
        val chachaNonce: ByteArray,
        val hmacKey: ByteArray
    ) {
        fun wipe() {
            chachaKey.fill(0)
            chachaNonce.fill(0)
            hmacKey.fill(0)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is MessageKeys) return false
            return chachaKey.contentEquals(other.chachaKey) &&
                chachaNonce.contentEquals(other.chachaNonce) &&
                hmacKey.contentEquals(other.hmacKey)
        }

        override fun hashCode(): Int {
            var result = chachaKey.contentHashCode()
            result = 31 * result + chachaNonce.contentHashCode()
            result = 31 * result + hmacKey.contentHashCode()
            return result
        }
    }

    const val VERSION: Byte = 2
    const val MIN_PLAINTEXT_SIZE = 1
    const val MAX_PLAINTEXT_SIZE = 65_535
    const val MIN_PAYLOAD_LENGTH = 99   // 1 version + 32 nonce + 2 len + 32 min pad + 32 mac
    const val MAX_PAYLOAD_LENGTH = 65_603 // 1 version + 32 nonce + 2 len + 65536 max pad + 32 mac
    const val MIN_BASE64_LENGTH = 132
    const val MAX_BASE64_LENGTH = 87_472

    private const val KEY_LENGTH = 32
    private const val NONCE_LENGTH = 32
    private const val CHACHA_NONCE_LENGTH = 12
    private const val MAC_LENGTH = 32
    private const val EXPANDED_KEY_LENGTH = KEY_LENGTH + CHACHA_NONCE_LENGTH + MAC_LENGTH // 76

    private val SALT = "nip44-v2".toByteArray(Charsets.UTF_8)
    private val secureRandom = SecureRandom()

    // MARK: - Key Schedule

    /**
     * Derives the 32-byte NIP-44 v2 conversation key using secp256k1 x-only ECDH
     * and `HKDF-Extract(salt = "nip44-v2", ikm = shared_x)`.
     */
    fun conversationKey(privateKey: ByteArray, peerXOnlyPublicKey: ByteArray): ByteArray {
        if (privateKey.size != KEY_LENGTH || peerXOnlyPublicKey.size != KEY_LENGTH) {
            throw Nip44v2Exception.InvalidKeyLength()
        }

        val d = BigInteger(1, privateKey)
        val n = NostrCrypto.secp256k1Params.n
        if (d <= BigInteger.ZERO || d >= n) {
            throw Nip44v2Exception.InvalidKey("Private key scalar out of range")
        }

        val x = BigInteger(1, peerXOnlyPublicKey)
        if (x >= NostrCrypto.secp256k1Curve.curve.field.characteristic) {
            throw Nip44v2Exception.InvalidKey("Public key x-coordinate out of field range")
        }

        val compressed = ByteArray(33)
        var sharedX: ByteArray? = null
        try {
            compressed[0] = 0x02 // BIP-340 even-Y lift
            System.arraycopy(peerXOnlyPublicKey, 0, compressed, 1, KEY_LENGTH)
            val peerPoint = try {
                NostrCrypto.secp256k1Curve.curve.decodePoint(compressed)
            } catch (_: Exception) {
                throw Nip44v2Exception.InvalidKey("Public key is not on secp256k1 curve")
            }
            if (peerPoint.isInfinity || !peerPoint.isValid) {
                throw Nip44v2Exception.InvalidKey("Public key point is invalid")
            }

            val sharedPoint = peerPoint.multiply(d).normalize()
            if (sharedPoint.isInfinity) {
                throw Nip44v2Exception.InvalidKey("ECDH produced point at infinity")
            }

            sharedX = sharedPoint.xCoord.encoded
            if (sharedX.size != KEY_LENGTH) {
                throw Nip44v2Exception.InvalidKey("Unexpected shared x-coordinate length")
            }

            // HKDF-Extract(salt = "nip44-v2", ikm = shared_x) == HMAC-SHA256(key = salt, msg = ikm)
            return hmacSha256(key = SALT, data = sharedX)
        } finally {
            compressed.fill(0)
            sharedX?.fill(0)
        }
    }

    /** Hex convenience overload for [conversationKey]. */
    fun conversationKey(privateKeyHex: String, peerXOnlyPublicKeyHex: String): ByteArray {
        val privBytes = decodeHex32(privateKeyHex)
        val pubBytes = try {
            decodeHex32(peerXOnlyPublicKeyHex)
        } catch (e: Exception) {
            privBytes.fill(0)
            throw e
        }
        return try {
            conversationKey(privBytes, pubBytes)
        } finally {
            privBytes.fill(0)
            pubBytes.fill(0)
        }
    }

    /**
     * Expands a 32-byte [conversationKey] and 32-byte [nonce] into
     * `(chachaKey: 32B, chachaNonce: 12B, hmacKey: 32B)` per RFC 5869 HKDF-Expand.
     */
    fun messageKeys(conversationKey: ByteArray, nonce: ByteArray): MessageKeys {
        if (conversationKey.size != KEY_LENGTH) throw Nip44v2Exception.InvalidKeyLength()
        if (nonce.size != NONCE_LENGTH) throw Nip44v2Exception.InvalidNonceLength()

        val okm = hkdfExpandSha256(
            prk = conversationKey,
            info = nonce,
            outputLength = EXPANDED_KEY_LENGTH
        )
        return try {
            MessageKeys(
                chachaKey = okm.copyOfRange(0, 32),
                chachaNonce = okm.copyOfRange(32, 44),
                hmacKey = okm.copyOfRange(44, 76)
            )
        } finally {
            okm.fill(0)
        }
    }

    /** RFC 5869 HKDF-Expand using HMAC-SHA256. */
    internal fun hkdfExpandSha256(prk: ByteArray, info: ByteArray, outputLength: Int): ByteArray {
        val hashLen = 32
        val n = (outputLength + hashLen - 1) / hashLen
        require(n in 1..255) { "HKDF output length out of range" }

        val okm = ByteArray(n * hashLen)
        val block = ByteArray(hashLen)
        val hmac = HMac(SHA256Digest())
        try {
            hmac.init(KeyParameter(prk))
            for (counter in 1..n) {
                hmac.reset()
                if (counter > 1) {
                    hmac.update(block, 0, hashLen)
                }
                hmac.update(info, 0, info.size)
                hmac.update(counter.toByte())
                hmac.doFinal(block, 0)
                System.arraycopy(block, 0, okm, (counter - 1) * hashLen, hashLen)
            }
            return okm.copyOf(outputLength)
        } finally {
            block.fill(0)
            okm.fill(0)
        }
    }

    // MARK: - Padding (NIP-44 exact integer formula)

    fun calcPaddedLength(unpaddedLength: Int): Int {
        if (unpaddedLength !in MIN_PLAINTEXT_SIZE..MAX_PLAINTEXT_SIZE) {
            throw Nip44v2Exception.InvalidPlaintextLength()
        }
        if (unpaddedLength <= 32) {
            return 32
        }
        // nextPower = 2^(floor(log2(unpaddedLength - 1)) + 1)
        val nextPower = 1 shl (32 - Integer.numberOfLeadingZeros(unpaddedLength - 1))
        val chunk = if (nextPower <= 256) 32 else nextPower / 8
        return chunk * (((unpaddedLength - 1) / chunk) + 1)
    }

    fun pad(plaintext: ByteArray): ByteArray {
        val len = plaintext.size
        val paddedLen = calcPaddedLength(len)
        val out = ByteArray(2 + paddedLen)
        out[0] = ((len ushr 8) and 0xFF).toByte()
        out[1] = (len and 0xFF).toByte()
        System.arraycopy(plaintext, 0, out, 2, len)
        return out
    }

    fun unpad(padded: ByteArray): ByteArray {
        if (padded.size < 2 + 32) {
            throw Nip44v2Exception.InvalidPadding()
        }
        val unpaddedLen = ((padded[0].toInt() and 0xFF) shl 8) or (padded[1].toInt() and 0xFF)
        if (unpaddedLen !in MIN_PLAINTEXT_SIZE..MAX_PLAINTEXT_SIZE) {
            throw Nip44v2Exception.InvalidPadding()
        }
        val expectedPaddedLen = calcPaddedLength(unpaddedLen)
        if (padded.size != 2 + expectedPaddedLen) {
            throw Nip44v2Exception.InvalidPadding()
        }
        var nonZeroPad = 0
        for (i in (2 + unpaddedLen) until padded.size) {
            nonZeroPad = nonZeroPad or (padded[i].toInt() and 0xFF)
        }
        if (nonZeroPad != 0) {
            throw Nip44v2Exception.InvalidPadding("Non-zero padding byte")
        }
        return padded.copyOfRange(2, 2 + unpaddedLen)
    }

    // MARK: - Encrypt & Decrypt

    /**
     * Encrypts [plaintext] using NIP-44 v2 and returns a standard Base64 payload
     * (`0x02 || nonce(32) || ciphertext || mac(32)`).
     */
    fun encrypt(
        plaintext: String,
        conversationKey: ByteArray,
        nonce: ByteArray? = null
    ): String {
        if (conversationKey.size != KEY_LENGTH) throw Nip44v2Exception.InvalidKeyLength()
        val plaintextBytes = plaintext.toByteArray(Charsets.UTF_8)
        if (plaintextBytes.size !in MIN_PLAINTEXT_SIZE..MAX_PLAINTEXT_SIZE) {
            plaintextBytes.fill(0)
            throw Nip44v2Exception.InvalidPlaintextLength()
        }

        val actualNonce = if (nonce != null) {
            if (nonce.size != NONCE_LENGTH) {
                plaintextBytes.fill(0)
                throw Nip44v2Exception.InvalidNonceLength()
            }
            nonce
        } else {
            ByteArray(NONCE_LENGTH).also { secureRandom.nextBytes(it) }
        }

        var keys: MessageKeys? = null
        var padded: ByteArray? = null
        try {
            keys = messageKeys(conversationKey, actualNonce)
            padded = pad(plaintextBytes)
            val ciphertext = chacha20Xor(padded, keys.chachaKey, keys.chachaNonce)
            val mac = hmacAad(keys.hmacKey, ciphertext, actualNonce)

            val payload = ByteArray(1 + NONCE_LENGTH + ciphertext.size + MAC_LENGTH)
            payload[0] = VERSION
            System.arraycopy(actualNonce, 0, payload, 1, NONCE_LENGTH)
            System.arraycopy(ciphertext, 0, payload, 1 + NONCE_LENGTH, ciphertext.size)
            System.arraycopy(mac, 0, payload, 1 + NONCE_LENGTH + ciphertext.size, MAC_LENGTH)
            return Base64.getEncoder().encodeToString(payload)
        } finally {
            plaintextBytes.fill(0)
            padded?.fill(0)
            keys?.wipe()
        }
    }

    /**
     * Decrypts a standard NIP-44 v2 Base64 [payload] using [conversationKey].
     * Fail-closed on unsupported version, invalid Base64, tampered MAC, invalid padding, or invalid UTF-8.
     */
    fun decrypt(payload: String, conversationKey: ByteArray): String {
        if (conversationKey.size != KEY_LENGTH) throw Nip44v2Exception.InvalidKeyLength()
        if (payload.isEmpty() || payload[0] == '#') {
            throw Nip44v2Exception.InvalidPayload()
        }
        if (payload.length !in MIN_BASE64_LENGTH..MAX_BASE64_LENGTH) {
            throw Nip44v2Exception.InvalidPayload()
        }
        val decoded = try {
            Base64.getDecoder().decode(payload)
        } catch (_: IllegalArgumentException) {
            throw Nip44v2Exception.InvalidPayload("Invalid Base64 encoding")
        }
        if (decoded.size !in MIN_PAYLOAD_LENGTH..MAX_PAYLOAD_LENGTH) {
            throw Nip44v2Exception.InvalidPayload("Decoded payload length out of range")
        }

        val payloadVersion = decoded[0].toInt() and 0xFF
        if (payloadVersion != VERSION.toInt()) {
            throw Nip44v2Exception.UnsupportedVersion(payloadVersion)
        }

        val nonce = decoded.copyOfRange(1, 1 + NONCE_LENGTH)
        val ciphertextEnd = decoded.size - MAC_LENGTH
        val ciphertext = decoded.copyOfRange(1 + NONCE_LENGTH, ciphertextEnd)
        val providedMac = decoded.copyOfRange(ciphertextEnd, decoded.size)

        var keys: MessageKeys? = null
        var padded: ByteArray? = null
        var unpadded: ByteArray? = null
        try {
            keys = messageKeys(conversationKey, nonce)
            val expectedMac = hmacAad(keys.hmacKey, ciphertext, nonce)
            if (!MessageDigest.isEqual(providedMac, expectedMac)) {
                throw Nip44v2Exception.InvalidMac()
            }

            padded = chacha20Xor(ciphertext, keys.chachaKey, keys.chachaNonce)
            unpadded = unpad(padded)

            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(unpadded)).toString()
            } catch (e: CharacterCodingException) {
                throw Nip44v2Exception.InvalidUtf8(e)
            }
        } finally {
            keys?.wipe()
            padded?.fill(0)
            unpadded?.fill(0)
        }
    }

    /**
     * Cheap syntactic probe matching iOS `NIP44v2.isLikelyNIP44v2Payload`:
     * returns true when [ciphertext] looks like a standard NIP-44 v2 Base64 payload
     * (version byte `0x02` -> Base64 chars `'A'` followed by `'g'..'v'`) and NOT a legacy `v2:` envelope.
     */
    fun isLikelyNip44v2Payload(ciphertext: String): Boolean {
        if (ciphertext.startsWith("v2:") || ciphertext.startsWith("#")) return false
        if (ciphertext.length !in MIN_BASE64_LENGTH..MAX_BASE64_LENGTH) return false
        return ciphertext[0] == 'A' && ciphertext[1] in 'g'..'v'
    }

    // MARK: - Internals

    private fun chacha20Xor(data: ByteArray, key: ByteArray, nonce: ByteArray): ByteArray {
        val engine = ChaCha7539Engine()
        engine.init(true, ParametersWithIV(KeyParameter(key), nonce))
        val out = ByteArray(data.size)
        engine.processBytes(data, 0, data.size, out, 0)
        return out
    }

    private fun hmacAad(key: ByteArray, message: ByteArray, aad: ByteArray): ByteArray {
        val hmac = HMac(SHA256Digest())
        hmac.init(KeyParameter(key))
        hmac.update(aad, 0, aad.size)
        hmac.update(message, 0, message.size)
        val out = ByteArray(MAC_LENGTH)
        hmac.doFinal(out, 0)
        return out
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val hmac = HMac(SHA256Digest())
        hmac.init(KeyParameter(key))
        hmac.update(data, 0, data.size)
        val out = ByteArray(MAC_LENGTH)
        hmac.doFinal(out, 0)
        return out
    }

    private fun decodeHex32(hex: String): ByteArray {
        if (hex.length != 64) throw Nip44v2Exception.InvalidKeyLength()
        return try {
            hex.hexToByteArray()
        } catch (_: Exception) {
            throw Nip44v2Exception.InvalidKey("Invalid hex key encoding")
        }
    }
}
