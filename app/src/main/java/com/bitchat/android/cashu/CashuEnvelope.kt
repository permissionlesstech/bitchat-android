package com.bitchat.android.cashu

import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * NIP-44 version 2 encryption of a payment payload to the receiver's request key `k` (NUT-XX).
 * This is the standard NIP-44, not the bitchat private envelope in NostrCrypto, so other Cashu
 * wallets can read it. Keep it byte-compatible with CashuEnvelope.swift and the shared vectors.
 */
object CashuEnvelope {
    class Sealed(val E: String, val c: String)

    private val curve = CustomNamedCurves.getByName("secp256k1")

    fun randomBytes(count: Int): ByteArray = ByteArray(count).also { SecureRandom().nextBytes(it) }

    private fun scalar(secret: ByteArray): BigInteger {
        require(secret.size == 32)
        return BigInteger(1, secret).also { require(it.signum() > 0 && it < curve.n) }
    }

    /** Compressed secp256k1 public key of a 32-byte secret. */
    fun publicKey(secret: ByteArray): ByteArray = curve.g.multiply(scalar(secret)).getEncoded(true)

    private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach(::update)
        doFinal()
    }

    fun conversationKey(secret: ByteArray, publicKey: ByteArray): ByteArray {
        require(publicKey.size == 33)
        val shared = curve.curve.decodePoint(publicKey).multiply(scalar(secret)).normalize()
        require(!shared.isInfinity)
        // HKDF-extract with the shared x coordinate as key material.
        return hmac("nip44-v2".toByteArray(), shared.affineXCoord.encoded)
    }

    /** HKDF-expand to 76 bytes: ChaCha key, ChaCha nonce, HMAC key. */
    private fun messageKeys(conversationKey: ByteArray, nonce: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
        var block = ByteArray(0)
        var keys = ByteArray(0)
        for (index in 1..3) {
            block = hmac(conversationKey, block, nonce, byteArrayOf(index.toByte()))
            keys += block
        }
        return Triple(keys.copyOfRange(0, 32), keys.copyOfRange(32, 44), keys.copyOfRange(44, 76))
    }

    /** IETF ChaCha20 (RFC 8439) keystream XOR, block counter starting at 0. */
    private fun chacha20(key: ByteArray, nonce: ByteArray, input: ByteArray): ByteArray {
        val engine = ChaCha7539Engine().apply { init(true, ParametersWithIV(KeyParameter(key), nonce)) }
        return ByteArray(input.size).also { engine.processBytes(input, 0, input.size, it, 0) }
    }

    fun paddedLength(length: Int): Int {
        if (length <= 32) return 32
        val nextPower = Integer.highestOneBit(length - 1) shl 1
        val chunk = if (nextPower <= 256) 32 else nextPower / 8
        return chunk * ((length - 1) / chunk + 1)
    }

    /** Returns the payer's ephemeral public key `E` (hex) and the NIP-44 payload `c`. */
    fun seal(plaintext: ByteArray, k: ByteArray, ephemeral: ByteArray = randomBytes(32), nonce: ByteArray = randomBytes(32)): Sealed {
        require(plaintext.size in 1..65_535 && nonce.size == 32)
        val (cipherKey, cipherNonce, macKey) = messageKeys(conversationKey(ephemeral, k), nonce)
        val padded = byteArrayOf((plaintext.size shr 8).toByte(), plaintext.size.toByte()) + plaintext +
            ByteArray(paddedLength(plaintext.size) - plaintext.size)
        val ciphertext = chacha20(cipherKey, cipherNonce, padded)
        val payload = byteArrayOf(2) + nonce + ciphertext + hmac(macKey, nonce, ciphertext)
        return Sealed(CashuDleq.hex(publicKey(ephemeral)), Base64.getEncoder().encodeToString(payload))
    }

    fun open(c: String, E: ByteArray, secret: ByteArray): ByteArray {
        val raw = Base64.getDecoder().decode(c)
        require(raw.size in 99..65_603 && raw[0] == 2.toByte())
        val nonce = raw.copyOfRange(1, 33)
        val ciphertext = raw.copyOfRange(33, raw.size - 32)
        val (cipherKey, cipherNonce, macKey) = messageKeys(conversationKey(secret, E), nonce)
        require(MessageDigest.isEqual(hmac(macKey, nonce, ciphertext), raw.copyOfRange(raw.size - 32, raw.size)))
        val padded = chacha20(cipherKey, cipherNonce, ciphertext)
        val length = (padded[0].toInt() and 255 shl 8) or (padded[1].toInt() and 255)
        require(length >= 1 && padded.size == 2 + paddedLength(length))
        return padded.copyOfRange(2, 2 + length)
    }
}
