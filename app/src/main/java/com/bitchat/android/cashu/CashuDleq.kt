package com.bitchat.android.cashu

import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.math.ec.ECPoint
import java.math.BigInteger
import java.security.MessageDigest

/**
 * Offline NUT-12 DLEQ verification: proves a proof was signed by the mint key `A` without
 * contacting the mint. CDK's own verify needs the network after a cold start, which defeats
 * offline receive, so this is done locally against keys cached in the wallet database.
 */
object CashuDleq {
    private val params = CustomNamedCurves.getByName("secp256k1")

    fun verify(secret: String, cHex: String, eHex: String, sHex: String, rHex: String, mintKeyHex: String): Boolean =
        runCatching {
            val e = unhex(eHex)
            val s = unhex(sHex)
            val r = unhex(rHex)
            require(e.size == 32 && s.size == 32 && r.size == 32)
            val a = params.curve.decodePoint(unhex(mintKeyHex))
            val c = params.curve.decodePoint(unhex(cHex))
            val y = hashToCurve(secret.toByteArray(Charsets.UTF_8))
            val (eInt, sInt, rInt) = listOf(e, s, r).map { BigInteger(1, it) }
            // Re-blind: C' = C + r·A, B' = Y + r·G
            val cBlind = c.add(a.multiply(rInt))
            val bBlind = y.add(params.g.multiply(rInt))
            // R1 = s·G − e·A, R2 = s·B' − e·C'
            val r1 = params.g.multiply(sInt).subtract(a.multiply(eInt))
            val r2 = bBlind.multiply(sInt).subtract(cBlind.multiply(eInt))
            hashE(r1, r2, a, cBlind).contentEquals(e)
        }.getOrDefault(false)

    /** NUT-00 hash_to_curve. */
    private fun hashToCurve(message: ByteArray): ECPoint {
        val msgHash = sha256("Secp256k1_HashToCurve_Cashu_".toByteArray() + message)
        for (counter in 0 until 65_536) {
            val le = byteArrayOf(counter.toByte(), (counter shr 8).toByte(), (counter shr 16).toByte(), (counter shr 24).toByte())
            runCatching { return params.curve.decodePoint(byteArrayOf(0x02) + sha256(msgHash + le)) }
        }
        error("no curve point")
    }

    /** NUT-12 hash_e: SHA-256 over the concatenated hex of the uncompressed points. */
    private fun hashE(vararg points: ECPoint): ByteArray =
        sha256(points.joinToString("") { hex(it.getEncoded(false)) }.toByteArray())

    internal fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    internal fun unhex(hex: String): ByteArray {
        require(hex.length % 2 == 0)
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
