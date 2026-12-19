package com.bitchat.android.features.media.remote

import com.bitchat.android.features.media.remote.RemoteMediaException.Reason
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.util.toHexString
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** AES-256-GCM with a fresh key per file. The server only ever sees `nonce || ciphertext || tag`. */
internal object RemoteMediaCipher {
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    const val OVERHEAD_BYTES = NONCE_BYTES + TAG_BYTES

    private val random = SecureRandom()

    class Sealed(
        val blob: ByteArray,
        val blobSha256: String,
        private val key: String,
        private val plainSha256: String,
        private val plainSize: Int
    ) {
        fun referenceAt(url: String, mimeType: String, fileName: String) = RemoteMediaReference(
            url = url,
            key = key,
            cipherSha256 = blobSha256,
            plainSha256 = plainSha256,
            mimeType = mimeType,
            fileName = fileName,
            sizeBytes = plainSize
        )
    }

    fun seal(plaintext: ByteArray): Sealed {
        if (plaintext.isEmpty()) throw RemoteMediaException(Reason.STORAGE)
        if (plaintext.size > RemoteMediaReference.MAX_PLAINTEXT_BYTES) {
            throw RemoteMediaException(Reason.TOO_LARGE)
        }
        val key = ByteArray(RemoteMediaReference.KEY_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val blob = nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce).doFinal(plaintext)
        return Sealed(
            blob = blob,
            blobSha256 = sha256Hex(blob),
            key = Base64.getUrlEncoder().withoutPadding().encodeToString(key),
            plainSha256 = sha256Hex(plaintext),
            plainSize = plaintext.size
        )
    }

    /** Returns the file only if the blob, the size and the decrypted bytes all match [reference]. */
    fun open(blob: ByteArray, reference: RemoteMediaReference): ByteArray {
        val key = reference.decodedKey()
        if (key == null ||
            blob.size != reference.sizeBytes + OVERHEAD_BYTES ||
            sha256Hex(blob) != reference.cipherSha256
        ) {
            throw RemoteMediaException(Reason.FAILED_SAFETY_CHECK)
        }
        val plaintext = try {
            cipher(Cipher.DECRYPT_MODE, key, blob.copyOf(NONCE_BYTES))
                .doFinal(blob, NONCE_BYTES, blob.size - NONCE_BYTES)
        } catch (error: GeneralSecurityException) {
            throw RemoteMediaException(Reason.FAILED_SAFETY_CHECK, error)
        }
        if (sha256Hex(plaintext) != reference.plainSha256) {
            throw RemoteMediaException(Reason.FAILED_SAFETY_CHECK)
        }
        return plaintext
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
}
