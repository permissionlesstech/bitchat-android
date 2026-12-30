package com.bitchat.android.ui

import com.bitchat.android.ui.message.countUnseenBelow
import com.bitchat.android.ui.message.isNewer
import com.bitchat.android.model.BitchatMessage
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollToLatestTest {

    private fun msg(id: String, sender: String = "alice") =
        BitchatMessage(id = id, sender = sender, content = id, timestamp = Date(0))

    private fun count(messages: List<BitchatMessage>, lastSeenID: String?) =
        countUnseenBelow(messages, lastSeenID) { it.sender == "me" }

    @Test
    fun `counts what others wrote since the last message on screen`() {
        val messages = listOf(
            msg("a"), msg("b"), msg("c"), msg("d", sender = "me"),
            BitchatMessage.appNotice("e"), msg("f")
        )

        assertEquals(2, count(messages, "b"))
        assertEquals(0, count(messages, "f"))
    }

    @Test
    fun `counts nothing without the message to count from`() {
        assertEquals(0, count(listOf(msg("a"), msg("b")), null))
        assertEquals(0, count(listOf(msg("a"), msg("b")), "dropped"))
        assertEquals(0, count(emptyList(), "a"))
    }

    @Test
    fun `scrolling back does not forget what was seen`() {
        val messages = listOf(msg("a"), msg("b"), msg("c"))

        assertTrue(isNewer(messages, "c", lastSeenID = "b"))
        assertFalse(isNewer(messages, "a", lastSeenID = "b"))
        assertFalse(isNewer(messages, "b", lastSeenID = "b"))
        assertFalse(isNewer(messages, "gone", lastSeenID = "b"))
        assertTrue(isNewer(messages, "a", lastSeenID = "dropped"))
    }
}
