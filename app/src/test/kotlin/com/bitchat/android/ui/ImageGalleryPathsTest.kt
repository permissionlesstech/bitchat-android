package com.bitchat.android.ui

import com.bitchat.android.ui.message.buildImageGalleryPaths
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.RemoteMediaReference
import java.util.Base64
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageGalleryPathsTest {

    @Test
    fun `buildImageGalleryPaths excludes undownloaded remote media and non-image messages`() {
        val remoteDescriptor = RemoteMediaReference(
            url = "https://example.invalid/blob",
            key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 1 }),
            cipherSha256 = "a".repeat(64),
            plainSha256 = "b".repeat(64),
            mimeType = "image/jpeg",
            fileName = "photo.jpg",
            sizeBytes = 1024,
        ).encode()

        val messages = listOf(
            BitchatMessage(
                id = "m1",
                sender = "alice",
                content = "plain text",
                timestamp = Date(1_000L),
                type = BitchatMessageType.Message,
            ),
            BitchatMessage(
                id = "m2",
                sender = "alice",
                content = "  images/local_one.jpg  ",
                timestamp = Date(2_000L),
                type = BitchatMessageType.Image,
            ),
            BitchatMessage(
                id = "m3",
                sender = "bob",
                content = remoteDescriptor,
                timestamp = Date(3_000L),
                type = BitchatMessageType.Image,
            ),
            BitchatMessage(
                id = "m4",
                sender = "alice",
                content = "   ",
                timestamp = Date(4_000L),
                type = BitchatMessageType.Image,
            ),
            BitchatMessage(
                id = "m5",
                sender = "bob",
                content = "images/local_two.jpg",
                timestamp = Date(5_000L),
                type = BitchatMessageType.Image,
            ),
        )

        assertEquals(
            listOf("images/local_one.jpg", "images/local_two.jpg"),
            buildImageGalleryPaths(messages),
        )
    }
}
