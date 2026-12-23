package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessageType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeaderUnreadTest {
    @Test
    fun `an unread conversation raises the messages dot`() {
        assertTrue(hasUnreadMessages(listOf(conversation(unreadCount = 1)), emptySet(), emptyMap()))
        assertFalse(hasUnreadMessages(listOf(conversation()), emptySet(), emptyMap()))
    }

    @Test
    fun `a muted conversation stays quiet`() {
        val muted = conversation(unreadCount = 3, isMuted = true, isNewGroup = true)

        assertFalse(hasUnreadMessages(listOf(muted), emptySet(), emptyMap()))
    }

    @Test
    fun `a group that was never opened raises the dot`() {
        assertTrue(hasUnreadMessages(listOf(conversation(isNewGroup = true)), emptySet(), emptyMap()))
    }

    @Test
    fun `only joined channels count`() {
        val unread = mapOf("#hikers" to 2)

        assertTrue(hasUnreadMessages(emptyList(), setOf("#hikers"), unread))
        assertFalse(hasUnreadMessages(emptyList(), setOf("#other"), unread))
    }

    private fun conversation(
        unreadCount: Int = 0,
        isMuted: Boolean = false,
        isNewGroup: Boolean = false
    ) = ConversationSummary(
        conversationID = "alice",
        displayName = "alice",
        unreadCount = unreadCount,
        latestMessageAt = 1L,
        latestActivityOrder = 1L,
        latestMessageType = BitchatMessageType.Message,
        latestMessagePreview = "hello",
        transport = DirectMessageTransport.MESH,
        nostrPubkey = null,
        identityAliases = setOf("alice"),
        isMuted = isMuted,
        isNewGroup = isNewGroup
    )
}
