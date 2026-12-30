package com.bitchat.android.ui

import com.bitchat.android.ui.chat.MessagesMark
import com.bitchat.android.ui.chat.messagesMark
import com.bitchat.android.chat.ConversationSummary
import com.bitchat.android.chat.DirectMessageTransport
import com.bitchat.android.groups.CrewCheckInPayload
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewTimed
import com.bitchat.android.model.BitchatMessageType
import org.junit.Assert.assertEquals
import org.junit.Test

class HeaderUnreadTest {
    @Test
    fun `an unread conversation raises the messages dot`() {
        assertEquals(MessagesMark.UNREAD, messagesMark(listOf(conversation(unreadCount = 1)), emptySet(), emptyMap()))
        assertEquals(MessagesMark.NONE, messagesMark(listOf(conversation()), emptySet(), emptyMap()))
    }

    @Test
    fun `a muted conversation stays quiet`() {
        val muted = conversation(unreadCount = 3, isMuted = true, isNewGroup = true)

        assertEquals(MessagesMark.NONE, messagesMark(listOf(muted), emptySet(), emptyMap()))
    }

    @Test
    fun `a group that was never opened raises the dot`() {
        assertEquals(MessagesMark.UNREAD, messagesMark(listOf(conversation(isNewGroup = true)), emptySet(), emptyMap()))
    }

    @Test
    fun `only joined channels count`() {
        val unread = mapOf("#hikers" to 2)

        assertEquals(MessagesMark.UNREAD, messagesMark(emptyList(), setOf("#hikers"), unread))
        assertEquals(MessagesMark.NONE, messagesMark(emptyList(), setOf("#other"), unread))
    }

    @Test
    fun `a call for help outranks unread messages, also in a muted group`() {
        val muted = conversation(isMuted = true, crewAlerts = listOf(sos))

        assertEquals(
            MessagesMark.ALERT,
            messagesMark(listOf(conversation(unreadCount = 1), muted), emptySet(), emptyMap())
        )
    }

    private val sos = CrewMemberPin(
        fingerprint = "ab".repeat(32),
        nickname = "alice",
        location = null,
        checkIn = CrewTimed(CrewCheckInPayload(CrewCheckInStatus.SOS), sentAtMs = 1L, expiresAtMs = 2L),
        updatedAtMs = 1L
    )

    private fun conversation(
        unreadCount: Int = 0,
        isMuted: Boolean = false,
        isNewGroup: Boolean = false,
        crewAlerts: List<CrewMemberPin> = emptyList()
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
        isNewGroup = isNewGroup,
        crewAlerts = crewAlerts
    )
}
