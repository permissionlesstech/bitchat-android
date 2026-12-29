package com.bitchat.android.ui.media

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerPhotosTest {

    private fun message(sender: String, content: String, atMs: Long, type: BitchatMessageType = BitchatMessageType.Image) =
        BitchatMessage(sender = sender, content = content, timestamp = Date(atMs), type = type)

    @Test
    fun `each photo says who sent it and when`() {
        val messages = listOf(
            message("alice#abcd", "/media/one.jpg", 1_000),
            message("me", "/media/two.jpg ", 2_000)
        )

        val photos = viewerPhotosOf(messages, listOf("/media/one.jpg", "/media/two.jpg")) { it.sender == "me" }

        assertEquals(listOf("one.jpg", "two.jpg"), photos.map { it.name })
        assertEquals(
            listOf(PhotoCaption("alice", 1_000), PhotoCaption(sender = null, sentAtMs = 2_000)),
            photos.map { it.caption }
        )
    }

    @Test
    fun `a text that names the file is not its message`() {
        val text = message("mallory", "/media/one.jpg", 5_000, BitchatMessageType.Message)

        assertNull(viewerPhotosOf(listOf(text), listOf("/media/one.jpg")) { false }.single().caption)
    }
}
