package com.bitchat.android.features.media.remote

import com.bitchat.android.features.media.remote.RemoteMediaException.Reason
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.nostr.protocol.hexToByteArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class RemoteMediaCipherTest {
    private val reference = requireNotNull(RemoteMediaReference.parse(RemoteMediaFixture.MARKER))
    private val blob = RemoteMediaFixture.BLOB_HEX.hexToByteArray()

    @Test
    fun `file sealed by iOS opens`() {
        assertEquals(
            RemoteMediaFixture.PLAINTEXT,
            String(RemoteMediaCipher.open(blob, reference))
        )
    }

    @Test
    fun `sealed file opens with the reference that describes it`() {
        val file = ByteArray(50_000) { it.toByte() }
        val sealed = RemoteMediaCipher.seal(file)
        val described = sealed.referenceAt("https://media.example.com/a", "image/jpeg", "a.jpg")

        assertEquals(file.size + RemoteMediaCipher.OVERHEAD_BYTES, sealed.blob.size)
        assertArrayEquals(file, RemoteMediaCipher.open(sealed.blob, described))
    }

    @Test
    fun `every file gets its own key and nonce`() {
        val file = byteArrayOf(1, 2, 3)
        val first = RemoteMediaCipher.seal(file)
        val second = RemoteMediaCipher.seal(file)

        assertFalse(first.blob.copyOf(12).contentEquals(second.blob.copyOf(12)))
        assertFalse(
            first.referenceAt("", "", "").key == second.referenceAt("", "", "").key
        )
    }

    @Test
    fun `anything that does not match the reference is refused`() {
        val tampered = blob.copyOf().also { it[20] = (it[20] + 1).toByte() }
        val otherKey = reference.copy(key = "A".repeat(43))

        assertUnsafe(tampered, reference)
        assertUnsafe(blob.copyOf(blob.size - 1), reference)
        assertUnsafe(ByteArray(0), reference)
        assertUnsafe(blob, otherKey)
        assertUnsafe(blob, reference.copy(sizeBytes = reference.sizeBytes + 1))
        assertUnsafe(blob, reference.copy(plainSha256 = "0".repeat(64)))
        assertUnsafe(blob, reference.copy(cipherSha256 = "0".repeat(64)))
    }

    @Test
    fun `file size limit is enforced before encrypting`() {
        val largest = ByteArray(RemoteMediaReference.MAX_PLAINTEXT_BYTES)
        RemoteMediaCipher.seal(largest)

        val error = assertThrows(RemoteMediaException::class.java) {
            RemoteMediaCipher.seal(ByteArray(largest.size + 1))
        }
        assertEquals(Reason.TOO_LARGE, error.reason)
    }

    private fun assertUnsafe(blob: ByteArray, reference: RemoteMediaReference) {
        val error = assertThrows(RemoteMediaException::class.java) {
            RemoteMediaCipher.open(blob, reference)
        }
        assertEquals(Reason.FAILED_SAFETY_CHECK, error.reason)
    }
}
