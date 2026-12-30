package com.bitchat.watch.ui.chat

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ChatRowKeysTest {
    private val keys = ChatRowKeys()

    private fun message(id: String, at: Long, type: BitchatMessageType = BitchatMessageType.Message) =
        BitchatMessage(
            id = id,
            sender = "alice",
            content = "/synthetic/$id",
            type = type,
            timestamp = Date(at),
            senderPeerID = "aaaaaaaaaaaaaaaa",
        )

    private fun note(id: String, at: Long) = message(id, at, BitchatMessageType.Audio)

    @Test
    fun `a voice note keeps its row when it takes the shared id`() {
        val (_, before) = keys.of(listOf(message("a", 1), note("local", 2)))
        val (_, after) = keys.of(listOf(message("a", 1), note("shared", 2)))
        assertEquals(before, after)
        // And for as long as it is there.
        assertEquals(before, keys.of(listOf(note("shared", 2), message("b", 3))).first())
    }

    @Test
    fun `another note or text is a row of its own`() {
        val before = keys.of(listOf(note("one", 1), message("two", 2)))
        assertNotEquals(before[0], keys.of(listOf(note("three", 3), message("two", 2)))[0])
        assertEquals(listOf("four"), keys.of(listOf(message("four", 2))))
    }

    @Test
    fun `keys are never shared, not even when the old id comes back`() {
        keys.of(listOf(note("local", 1)))
        keys.of(listOf(note("shared", 1)))
        val both = keys.of(listOf(note("shared", 1), note("local", 1)))
        assertEquals(2, both.toSet().size)
        assertEquals(both, keys.of(listOf(note("shared", 1), note("local", 1))))
    }
}
