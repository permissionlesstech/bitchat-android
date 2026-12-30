package com.bitchat.android.services

import android.net.Uri
import android.util.Base64
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import androidx.core.net.toUri
import java.lang.ref.WeakReference

/**
 * QR verification helpers: schema, signing, and basic challenge/response helpers.
 */
object VerificationService {
    private const val CONTEXT = "bitchat-verify-v1"
    private const val RESPONSE_CONTEXT = "bitchat-verify-resp-v1"

    private var encryptionServiceRef: WeakReference<EncryptionService>? = null

    fun configure(encryptionService: EncryptionService) {
        this.encryptionServiceRef = WeakReference(encryptionService)
    }

    data class VerificationQR(
        val v: Int,
        val noiseKeyHex: String,
        val signKeyHex: String,
        val npub: String?,
        val nickname: String,
        val ts: Long,
        val nonceB64: String,
        val sigHex: String
    ) {
        fun canonicalBytes(): ByteArray {
            val out = ByteArrayOutputStream()

            fun appendField(value: String) {
                val data = value.toByteArray(Charsets.UTF_8)
                val len = minOf(data.size, 255)
                out.write(len)
                out.write(data, 0, len)
            }

            appendField(CONTEXT)
            appendField(v.toString())
            appendField(noiseKeyHex.lowercase())
            appendField(signKeyHex.lowercase())
            appendField(npub ?: "")
            appendField(nickname)
            appendField(ts.toString())
            appendField(nonceB64)
            return out.toByteArray()
        }

        fun toUrlString(): String {
            val builder = Uri.Builder()
                .scheme("bitchat")
                .authority("verify")
                .appendQueryParameter("v", v.toString())
                .appendQueryParameter("noise", noiseKeyHex)
                .appendQueryParameter("sign", signKeyHex)
                .appendQueryParameter("nick", nickname)
                .appendQueryParameter("ts", ts.toString())
                .appendQueryParameter("nonce", nonceB64)
                .appendQueryParameter("sig", sigHex)
            if (npub != null) {
                builder.appendQueryParameter("npub", npub)
            }
            return builder.build().toString()
        }

        companion object {
            fun fromUrlString(urlString: String): VerificationQR? {
                val uri = runCatching { urlString.toUri() }.getOrNull() ?: return null
                if (uri.scheme != "bitchat" || uri.host != "verify") return null

                val vStr = uri.getQueryParameter("v") ?: return null
                val v = vStr.toIntOrNull() ?: return null
                val noise = uri.getQueryParameter("noise") ?: return null
                val sign = uri.getQueryParameter("sign") ?: return null
                val nick = uri.getQueryParameter("nick") ?: return null
                val tsStr = uri.getQueryParameter("ts") ?: return null
                val ts = tsStr.toLongOrNull() ?: return null
                val nonce = uri.getQueryParameter("nonce") ?: return null
                val sig = uri.getQueryParameter("sig") ?: return null
                val npub = uri.getQueryParameter("npub")

                return VerificationQR(
                    v = v,
                    noiseKeyHex = noise,
                    signKeyHex = sign,
                    npub = npub,
                    nickname = nick,
                    ts = ts,
                    nonceB64 = nonce,
                    sigHex = sig
                )
            }
        }
    }

    fun buildMyQRString(nickname: String, npub: String?): String? {
        val service = encryptionServiceRef?.get() ?: return null
        val cache = Cache.last
        if (cache != null && cache.nickname == nickname && cache.npub == npub) {
            if (System.currentTimeMillis() - cache.builtAtMs < 60_000L) {
                return cache.value
            }
        }

        val noiseKey = service.getStaticPublicKey()?.hexEncodedString() ?: return null
        val signKey = service.getSigningPublicKey()?.hexEncodedString() ?: return null
        val ts = System.currentTimeMillis() / 1000L
        val nonce = ByteArray(16)
        SecureRandom().nextBytes(nonce)
        val nonceB64 = Base64.encodeToString(
            nonce,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        val payload = VerificationQR(
            v = 1,
            noiseKeyHex = noiseKey,
            signKeyHex = signKey,
            npub = npub,
            nickname = nickname,
            ts = ts,
            nonceB64 = nonceB64,
            sigHex = ""
        )

        val signature = service.signData(payload.canonicalBytes()) ?: return null
        val signed = payload.copy(sigHex = signature.hexEncodedString())
        val out = signed.toUrlString()
        Cache.last = CacheEntry(nickname, npub, System.currentTimeMillis(), out)
        return out
    }

    /** What a scanned code turned out to be. Only [Valid] may be acted on. */
    sealed interface ScannedQR {
        data class Valid(val qr: VerificationQR) : ScannedQR

        /** Properly signed, but its time is too far from this phone's clock, either way. */
        data object Expired : ScannedQR

        /** Something else, or a code that was tampered with. */
        data object Invalid : ScannedQR
    }

    fun readScannedQR(
        urlString: String,
        maxAgeSeconds: Long = AppConstants.Verification.QR_MAX_AGE_SECONDS,
        nowSeconds: Long = System.currentTimeMillis() / 1000L
    ): ScannedQR {
        val service = encryptionServiceRef?.get() ?: return ScannedQR.Invalid
        val qr = VerificationQR.fromUrlString(urlString) ?: return ScannedQR.Invalid
        val sig = qr.sigHex.dataFromHexString() ?: return ScannedQR.Invalid
        val signKey = qr.signKeyHex.dataFromHexString() ?: return ScannedQR.Invalid
        if (!service.verifyEd25519Signature(sig, qr.canonicalBytes(), signKey)) return ScannedQR.Invalid

        // Freshness in both directions: a future-dated timestamp must not
        // buy a QR a longer validity window than a fresh one gets. Extreme
        // timestamps saturate the skew instead of wrapping into an accepted age.
        if (verificationTimestampSkewSeconds(nowSeconds, qr.ts) > maxAgeSeconds) return ScannedQR.Expired
        return ScannedQR.Valid(qr)
    }

    fun buildVerifyChallenge(noiseKeyHex: String, nonceA: ByteArray): ByteArray {
        val noiseData = noiseKeyHex.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(0x01)
        out.write(minOf(noiseData.size, 255))
        out.write(noiseData, 0, minOf(noiseData.size, 255))
        out.write(0x02)
        out.write(minOf(nonceA.size, 255))
        out.write(nonceA, 0, minOf(nonceA.size, 255))
        return out.toByteArray()
    }

    fun buildVerifyResponse(noiseKeyHex: String, nonceA: ByteArray): ByteArray? {
        val service = encryptionServiceRef?.get() ?: return null
        val noiseData = noiseKeyHex.toByteArray(Charsets.UTF_8)
        val msg = ByteArrayOutputStream()
        msg.write(RESPONSE_CONTEXT.toByteArray(Charsets.UTF_8))
        msg.write(minOf(noiseData.size, 255))
        msg.write(noiseData, 0, minOf(noiseData.size, 255))
        msg.write(nonceA)
        val sig = service.signData(msg.toByteArray()) ?: return null

        val out = ByteArrayOutputStream()
        out.write(0x01)
        out.write(minOf(noiseData.size, 255))
        out.write(noiseData, 0, minOf(noiseData.size, 255))
        out.write(0x02)
        out.write(minOf(nonceA.size, 255))
        out.write(nonceA, 0, minOf(nonceA.size, 255))
        out.write(0x03)
        out.write(minOf(sig.size, 255))
        out.write(sig, 0, minOf(sig.size, 255))
        return out.toByteArray()
    }

    fun parseVerifyChallenge(data: ByteArray): Pair<String, ByteArray>? {
        val (noiseBytes, afterNoise) = readTlv(data, 0, 0x01) ?: return null
        val (nonce, _) = readTlv(data, afterNoise, 0x02) ?: return null
        return noiseBytes.toString(Charsets.UTF_8) to nonce
    }

    data class VerifyResponse(val noiseKeyHex: String, val nonceA: ByteArray, val signature: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as VerifyResponse

            if (noiseKeyHex != other.noiseKeyHex) return false
            if (!nonceA.contentEquals(other.nonceA)) return false
            if (!signature.contentEquals(other.signature)) return false

            return true
        }

        override fun hashCode(): Int {
            var result = noiseKeyHex.hashCode()
            result = 31 * result + nonceA.contentHashCode()
            result = 31 * result + signature.contentHashCode()
            return result
        }
    }

    fun parseVerifyResponse(data: ByteArray): VerifyResponse? {
        val (noiseBytes, afterNoise) = readTlv(data, 0, 0x01) ?: return null
        val (nonce, afterNonce) = readTlv(data, afterNoise, 0x02) ?: return null
        val (sig, _) = readTlv(data, afterNonce, 0x03) ?: return null
        return VerifyResponse(noiseBytes.toString(Charsets.UTF_8), nonce, sig)
    }

    private fun readTlv(data: ByteArray, offset: Int, expectedType: Int): Pair<ByteArray, Int>? {
        if (data.size - offset < 2) return null
        val type = data[offset].toInt() and 0xFF
        if (type != expectedType) return null
        val length = data[offset + 1].toInt() and 0xFF
        val valueStart = offset + 2
        if (length > data.size - valueStart) return null
        return data.copyOfRange(valueStart, valueStart + length) to (valueStart + length)
    }

    fun verifyResponseSignature(
        noiseKeyHex: String,
        nonceA: ByteArray,
        signature: ByteArray,
        signerPublicKeyHex: String
    ): Boolean {
        val service = encryptionServiceRef?.get() ?: return false
        val noiseData = noiseKeyHex.toByteArray(Charsets.UTF_8)
        val msg = ByteArrayOutputStream()
        msg.write(RESPONSE_CONTEXT.toByteArray(Charsets.UTF_8))
        msg.write(minOf(noiseData.size, 255))
        msg.write(noiseData, 0, minOf(noiseData.size, 255))
        msg.write(nonceA)
        val signerKey = signerPublicKeyHex.dataFromHexString() ?: return false
        return service.verifyEd25519Signature(signature, msg.toByteArray(), signerKey)
    }

    private data class CacheEntry(
        val nickname: String,
        val npub: String?,
        val builtAtMs: Long,
        val value: String
    )

    private object Cache {
        var last: CacheEntry? = null
    }
}

/** Absolute age in seconds, saturating when the difference cannot fit in a Long. */
internal fun verificationTimestampSkewSeconds(nowSeconds: Long, qrTimestampSeconds: Long): Long {
    val difference = if (nowSeconds >= qrTimestampSeconds) {
        nowSeconds - qrTimestampSeconds
    } else {
        qrTimestampSeconds - nowSeconds
    }
    // The ordered subtraction is nonnegative mathematically. A negative result
    // means signed overflow (including Long.MIN_VALUE, whose abs is negative).
    return if (difference < 0) Long.MAX_VALUE else difference
}
