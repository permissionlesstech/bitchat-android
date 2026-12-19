package com.bitchat.android.features.media.remote

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.model.mediaFileName
import com.bitchat.android.model.remoteMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64
import java.util.Date

class RemoteMediaReferenceTest {
    private val reference = RemoteMediaReference(
        url = RemoteMediaFixture.URL,
        key = RemoteMediaFixture.KEY,
        cipherSha256 = RemoteMediaFixture.CIPHER_SHA256,
        plainSha256 = RemoteMediaFixture.PLAIN_SHA256,
        mimeType = "image/jpeg",
        fileName = "photo.jpg",
        sizeBytes = RemoteMediaFixture.PLAINTEXT.length
    )

    @Test
    fun `marker written by iOS parses`() {
        assertEquals(reference, RemoteMediaReference.parse(RemoteMediaFixture.MARKER))
        assertEquals(reference, RemoteMediaReference.parse(" ${RemoteMediaFixture.MARKER}\n"))
    }

    @Test
    fun `encoded marker has sorted keys and no padding`() {
        val marker = reference.encode()
        val payload = marker.removePrefix("[bitchat-media:v1:").removeSuffix("]")

        assertFalse('=' in payload)
        assertEquals(
            """{"h":"${reference.cipherSha256}","k":"${reference.key}","m":"image/jpeg",""" +
                """"n":"photo.jpg","p":"${reference.plainSha256}","s":15,"u":"${reference.url}","v":1}""",
            String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)
        )
        assertEquals(reference, RemoteMediaReference.parse(marker))
    }

    @Test
    fun `malformed references are rejected`() {
        val valid = reference.encode()
        val invalid = listOf(
            "",
            "look at $valid",
            "$valid thanks",
            "[bitchat-media:v1:]",
            "[bitchat-media:v1:not base64!]",
            marker("null"),
            marker("[]"),
            marker("{}"),
            marker("""{"v":"one"}"""),
            valid.replace("v1", "v2"),
            reference.copy(sizeBytes = 0).encode(),
            reference.copy(sizeBytes = RemoteMediaReference.MAX_PLAINTEXT_BYTES + 1).encode(),
            reference.copy(key = "AAEC").encode(),
            reference.copy(key = "").encode(),
            reference.copy(cipherSha256 = "ab").encode(),
            reference.copy(plainSha256 = "z".repeat(64)).encode(),
            reference.copy(url = "https://media.example.com/" + "a".repeat(1024)).encode()
        )

        invalid.forEach { assertNull(it.take(60), RemoteMediaReference.parse(it)) }
    }

    @Test
    fun `every field is required`() {
        val complete = String(
            Base64.getUrlDecoder()
                .decode(reference.encode().removePrefix("[bitchat-media:v1:").removeSuffix("]"))
        )
        assertNotNull(RemoteMediaReference.parse(marker(complete)))
        listOf("h", "k", "m", "n", "p", "s", "u", "v").forEach { field ->
            val incomplete = complete.replace("\"$field\":", "\"other\":")
            assertNull(field, RemoteMediaReference.parse(marker(incomplete)))
        }
    }

    @Test
    fun `local file name cannot leave its directory or get an executable type`() {
        fun nameFor(fileName: String, mimeType: String = "image/jpeg") =
            reference.copy(fileName = fileName, mimeType = mimeType).localFileName

        assertEquals("photo.png", nameFor("photo.png"))
        assertEquals("secret.jpg", nameFor("../../databases/secret"))
        assertEquals("secret.jpg", nameFor("..\\secret.apk"))
        assertEquals("voice.m4a", nameFor("voice.html", "audio/mp4"))
        assertEquals("notes.bin", nameFor("notes.apk", "application/octet-stream"))
        assertEquals("media.jpg", nameFor(""))
    }

    @Test
    fun `printing a reference does not reveal the key`() {
        assertFalse(reference.key in reference.toString())
        assertFalse(reference.url in reference.toString())
    }

    @Test
    fun `only media messages expose a reference`() {
        val text = BitchatMessage(
            sender = "alice",
            content = reference.encode(),
            timestamp = Date(0)
        )
        assertNull(text.remoteMedia)

        val pending = text.copy(type = BitchatMessageType.Image)
        assertEquals(reference, pending.remoteMedia)
        assertEquals("photo.jpg", pending.mediaFileName)

        val loaded = pending.copy(content = "/data/images/incoming/photo.jpg")
        assertNull(loaded.remoteMedia)
        assertEquals("photo.jpg", loaded.mediaFileName)
    }

    private fun marker(json: String): String =
        "[bitchat-media:v1:" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray()) + "]"
}
