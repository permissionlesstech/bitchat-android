package com.bitchat.android.nostr

import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.math.ec.ECPoint
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared BIP-340 Schnorr signing and verification over secp256k1.
 * Lives in `:core:mesh` so both mesh favorite-binding proofs and Nostr events
 * use a single implementation.
 */
object Bip340Schnorr {

    private val secureRandom = SecureRandom()
    private val secp256k1Curve = CustomNamedCurves.getByName("secp256k1")
    private val secp256k1Params = ECDomainParameters(
        secp256k1Curve.curve,
        secp256k1Curve.g,
        secp256k1Curve.n,
        secp256k1Curve.h
    )
    private val sha256ThreadLocal = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
    private val tagHashCache = ConcurrentHashMap<String, ByteArray>()

    private fun taggedHash(tag: String, data: ByteArray): ByteArray {
        val tagHash = tagHashCache.computeIfAbsent(tag) { key ->
            val md = sha256ThreadLocal.get()!!
            md.reset()
            md.digest(key.toByteArray(Charsets.UTF_8))
        }
        val digest = sha256ThreadLocal.get()!!
        digest.reset()
        digest.update(tagHash)
        digest.update(tagHash)
        digest.update(data)
        return digest.digest()
    }

    private fun hasEvenY(point: ECPoint): Boolean {
        val yCoord = point.normalize().yCoord.encoded
        return (yCoord[yCoord.size - 1].toInt() and 1) == 0
    }

    private fun liftX(xBytes: ByteArray): ECPoint? {
        if (xBytes.size != 32) return null
        val x = BigInteger(1, xBytes)
        if (x >= secp256k1Params.curve.field.characteristic) return null
        return try {
            val compressed = ByteArray(33)
            compressed[0] = 0x02
            System.arraycopy(xBytes, 0, compressed, 1, 32)
            val point = secp256k1Curve.curve.decodePoint(compressed).normalize()
            if (point.isInfinity || !hasEvenY(point)) null else point
        } catch (_: Exception) {
            null
        }
    }

    /**
     * BIP-340 Schnorr signature creation over a 32-byte [messageHash].
     * Returns 64-byte signature (`r || s`) as lowercase hex.
     */
    fun sign(messageHash: ByteArray, privateKeyHex: String): String {
        require(messageHash.size == 32) { "Message hash must be 32 bytes" }

        val privateKeyBytes = privateKeyHex.dataFromHexString()
        require(privateKeyBytes != null && privateKeyBytes.size == 32) { "Private key must be 32 bytes" }

        val d = BigInteger(1, privateKeyBytes)
        require(d > BigInteger.ZERO && d < secp256k1Params.n) { "Invalid private key" }

        val p = secp256k1Params.g.multiply(d).normalize()
        val (adjustedD, publicKeyBytes) = if (hasEvenY(p)) {
            Pair(d, p.xCoord.encoded)
        } else {
            Pair(secp256k1Params.n.subtract(d), p.xCoord.encoded)
        }

        val k = generateNonce(adjustedD, messageHash, publicKeyBytes)
        val rPoint = secp256k1Params.g.multiply(k).normalize()
        val adjustedK = if (hasEvenY(rPoint)) k else secp256k1Params.n.subtract(k)
        val r = rPoint.xCoord.encoded

        val challengeData = ByteArray(96)
        System.arraycopy(r, 0, challengeData, 0, 32)
        System.arraycopy(publicKeyBytes, 0, challengeData, 32, 32)
        System.arraycopy(messageHash, 0, challengeData, 64, 32)

        val eBytes = taggedHash("BIP0340/challenge", challengeData)
        val e = BigInteger(1, eBytes).mod(secp256k1Params.n)
        val s = adjustedK.add(e.multiply(adjustedD)).mod(secp256k1Params.n)

        val rPadded = ByteArray(32)
        val sPadded = ByteArray(32)
        System.arraycopy(r, 0, rPadded, 0, minOf(32, r.size))

        val sBytes = s.toByteArray()
        if (sBytes.size <= 32) {
            val srcStart = maxOf(0, sBytes.size - 32)
            val destStart = maxOf(0, 32 - sBytes.size)
            val length = minOf(sBytes.size, 32)
            System.arraycopy(sBytes, srcStart, sPadded, destStart, length)
        } else {
            System.arraycopy(sBytes, sBytes.size - 32, sPadded, 0, 32)
        }

        return (rPadded + sPadded).hexEncodedString()
    }

    /** BIP-340 Schnorr verification for hex-encoded signature and x-only public key. */
    fun verify(messageHash: ByteArray, signatureHex: String, publicKeyHex: String): Boolean {
        val signatureBytes = signatureHex.dataFromHexString() ?: return false
        val publicKeyBytes = publicKeyHex.dataFromHexString() ?: return false
        return verify(messageHash, signatureBytes, publicKeyBytes)
    }

    /** BIP-340 Schnorr verification for raw 64-byte signature and 32-byte x-only public key. */
    fun verify(messageHash: ByteArray, signatureBytes: ByteArray, publicKeyBytes: ByteArray): Boolean {
        return try {
            if (messageHash.size != 32 || signatureBytes.size != 64 || publicKeyBytes.size != 32) {
                return false
            }

            val r = signatureBytes.copyOfRange(0, 32)
            val sBytes = signatureBytes.copyOfRange(32, 64)
            val rBigInt = BigInteger(1, r)
            val s = BigInteger(1, sBytes)

            if (rBigInt >= secp256k1Params.curve.field.characteristic) return false
            if (s >= secp256k1Params.n) return false

            val p = liftX(publicKeyBytes) ?: return false

            val challengeData = ByteArray(96)
            System.arraycopy(r, 0, challengeData, 0, 32)
            System.arraycopy(publicKeyBytes, 0, challengeData, 32, 32)
            System.arraycopy(messageHash, 0, challengeData, 64, 32)

            val eBytes = taggedHash("BIP0340/challenge", challengeData)
            val e = BigInteger(1, eBytes).mod(secp256k1Params.n)

            val sG = secp256k1Params.g.multiply(s)
            val eP = p.multiply(e)
            val rPoint = sG.subtract(eP).normalize()
            if (rPoint.isInfinity || !hasEvenY(rPoint)) return false

            r.contentEquals(rPoint.xCoord.encoded)
        } catch (_: Exception) {
            false
        }
    }

    private fun generateNonce(
        privateKey: BigInteger,
        messageHash: ByteArray,
        publicKeyBytes: ByteArray
    ): BigInteger {
        val privateKeyBytes = privateKey.toByteArray()
        val random = ByteArray(32)
        val md = sha256ThreadLocal.get()!!
        while (true) {
            secureRandom.nextBytes(random)
            md.reset()
            md.update(privateKeyBytes)
            md.update(messageHash)
            md.update(publicKeyBytes)
            md.update(random)
            val nonce = BigInteger(1, md.digest()).mod(secp256k1Params.n)
            if (nonce != BigInteger.ZERO) return nonce
        }
    }
}
