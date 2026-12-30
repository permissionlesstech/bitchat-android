package com.bitchat.android.ui

import com.bitchat.android.ui.chat.hasVisibleMessages
import com.bitchat.android.ui.people.OpenTimeline
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenTimelineTest {

    private val latest = message("latest", "see you there")
    private val history = listOf(message("first", "hello"), message("second", "on my way"), latest)

    @Test
    fun `nothing shows until the whole history is read`() {
        val timeline = OpenTimeline()

        assertNull(timeline.update(listOf(latest), isLoaded = false, isSelected = false))
        assertEquals(history, timeline.update(history, isLoaded = true, isSelected = false))
        assertEquals(history, timeline.update(history, isLoaded = true, isSelected = true))
    }

    @Test
    fun `a chat keeps its messages while it slides away`() {
        val timeline = OpenTimeline()
        timeline.update(history, isLoaded = true, isSelected = true)

        // Closing keeps only the latest message in memory.
        assertEquals(history, timeline.update(listOf(latest), isLoaded = false, isSelected = false))
    }

    @Test
    fun `an open chat follows new and deleted messages`() {
        val timeline = OpenTimeline()
        timeline.update(history, isLoaded = true, isSelected = true)

        val withReply = history + message("reply", "great")
        assertEquals(withReply, timeline.update(withReply, isLoaded = true, isSelected = true))
        assertEquals(emptyList<BitchatMessage>(), timeline.update(emptyList(), isLoaded = true, isSelected = true))
    }

    @Test
    fun `reactions alone leave a conversation empty`() {
        val reaction = message("reaction", MessageReactionCodec.encode("👍", "a1b2c3d4"))

        assertFalse(emptyList<BitchatMessage>().hasVisibleMessages())
        assertFalse(listOf(reaction).hasVisibleMessages())
        assertTrue(listOf(reaction, latest).hasVisibleMessages())
    }

    private fun message(id: String, content: String) = BitchatMessage(
        id = id,
        sender = "alice",
        content = content,
        timestamp = Date(1_000L),
    )
}
