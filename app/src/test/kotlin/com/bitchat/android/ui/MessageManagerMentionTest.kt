package com.bitchat.android.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Under Robolectric because link detection needs `android.util.Patterns`. */
@RunWith(RobolectricTestRunner::class)
class MessageManagerMentionTest {
    private val manager = MessageManager(ChatState(CoroutineScope(Dispatchers.Unconfined)))

    private fun mentions(content: String) =
        manager.parseMentions(content, setOf("alice", "bob"), "carol")

    @Test
    fun `a name inside a link mentions no one`() {
        assertEquals(emptyList<String>(), mentions("https://mastodon.social/@alice"))
    }

    @Test
    fun `a mention beside a link still counts`() {
        assertEquals(listOf("bob"), mentions("@bob look at https://youtube.com/@alice"))
    }
}
