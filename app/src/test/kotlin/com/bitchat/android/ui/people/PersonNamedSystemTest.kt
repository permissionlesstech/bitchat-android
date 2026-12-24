package com.bitchat.android.ui.people

import com.bitchat.android.chat.PublicChatInterest
import com.bitchat.android.chat.buildConversationSummaries
import com.bitchat.android.chat.command.actionLineOf
import com.bitchat.android.chat.publicChatInterest
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.ui.message.MessageGrouping
import com.bitchat.android.ui.message.countUnseenBelow
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.replies.ReplyPreviewLabels
import java.util.Date
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The app once wrote its own lines under the name "system". Somebody who picks it is a person. */
class PersonNamedSystemTest {
    private val peerID = "1122334455667788"

    @Before
    fun setUp() = AppStateStore.clear()

    @After
    fun tearDown() = AppStateStore.clear()

    @Test
    fun `they can be answered and can react`() {
        assertNotNull(QuotedReplies.target(message("hello"), ReplyPreviewLabels.ENGLISH))
        assertTrue(MessageReactionCodec.isReaction(message("[react:abcd1234:👍]")))
    }

    @Test
    fun `their messages carry their name and form a run`() {
        assertTrue(MessageGrouping.shouldGroup(message("hello"), message("again")))
        assertEquals("🫂 system hugs bob", actionLineOf(message("* 🫂 system hugs bob *")))
    }

    @Test
    fun `they are talking in a public chat`() {
        val messages = listOf(message("one"), message("two"), message("three"))

        assertEquals(PublicChatInterest.ACTIVE, publicChatInterest(messages, "aaaaaaaaaaaaaaaa", "me"))
        assertEquals(2, countUnseenBelow(messages, messages.first().id) { false })
    }

    @Test
    fun `their private chat has a name and counts as unread`() {
        val incoming = message("hello", isPrivate = true)
        AppStateStore.addPrivateMessage(peerID, incoming)

        assertEquals(mapOf(peerID to 1), AppStateStore.unreadPrivateMessageCounts.value)
        val summary = buildConversationSummaries(
            unreadConversationIDs = setOf(peerID),
            privateChats = mapOf(peerID to listOf(incoming)),
            myPeerID = "aaaaaaaaaaaaaaaa",
            canonicalize = { it },
            isMessageRead = { false }
        ).single()
        assertEquals("system", summary.displayName)
        assertEquals(1, summary.unreadCount)
    }

    private fun message(content: String, isPrivate: Boolean = false) = BitchatMessage(
        sender = "system",
        content = content,
        timestamp = Date(1_700_000_000_000L),
        isPrivate = isPrivate,
        recipientNickname = "me".takeIf { isPrivate },
        senderPeerID = peerID
    )
}
