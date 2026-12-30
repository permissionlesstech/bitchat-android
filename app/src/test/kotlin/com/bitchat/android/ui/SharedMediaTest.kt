package com.bitchat.android.ui

import com.bitchat.android.ui.people.SharedMediaItem
import com.bitchat.android.ui.people.sharedMediaIn
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedMediaTest {

    @Test
    fun `photos, videos and files are listed, the latest first`() {
        val media = sharedMediaIn(
            listOf(
                message("photo", BitchatMessageType.Image, "/media/photo.jpg"),
                message("text", BitchatMessageType.Message, "hello"),
                message("video", BitchatMessageType.Video, "/media/video_0011223344556677.mp4"),
                message("voice", BitchatMessageType.Audio, "/media/voice.m4a"),
                message("file", BitchatMessageType.File, "/media/notes.pdf"),
            ),
            isOwn = { false }
        )

        assertEquals(listOf("file", "video", "photo"), media.map { it.messageID })
        assertEquals(listOf(false, true, true), media.map { it.isPicture })
    }

    @Test
    fun `a video still being streamed is not listed yet`() {
        val live = message("live", BitchatMessageType.Video, "/live/video_live_0011223344556677_peer_dm.mp4")

        assertEquals(emptyList<SharedMediaItem>(), sharedMediaIn(listOf(live), isOwn = { false }))
    }

    private fun message(id: String, type: BitchatMessageType, content: String) = BitchatMessage(
        id = id,
        sender = "alice",
        content = content,
        type = type,
        timestamp = Date(100L),
        isPrivate = true
    )
}
