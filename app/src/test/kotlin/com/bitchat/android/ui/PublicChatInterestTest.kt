package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Date

class PublicChatInterestTest {
    private val me = "aaaaaaaaaaaaaaaa"
    private val other = "bbbbbbbbbbbbbbbb"

    private fun message(content: String, sender: String = "alice", peerID: String? = other) =
        BitchatMessage(sender = sender, content = content, timestamp = Date(0), senderPeerID = peerID)

    private fun interest(vararg messages: BitchatMessage) = publicChatInterest(messages.toList(), me, "me")

    @Test
    fun `a chat is active once other people have written a few messages`() {
        assertEquals(PublicChatInterest.NONE, interest())
        assertEquals(PublicChatInterest.NONE, interest(message("one"), message("two")))
        assertEquals(PublicChatInterest.ACTIVE, interest(message("one"), message("two"), message("three")))
    }

    @Test
    fun `our own messages and system lines are nobody talking`() {
        assertEquals(
            PublicChatInterest.NONE,
            interest(
                message("one"),
                message("two"),
                message("@me", sender = "me", peerID = me),
                message("@me joined", sender = MessageReactionCodec.SYSTEM_SENDER, peerID = null)
            )
        )
    }

    @Test
    fun `one mention is enough, whoever shares our name`() {
        assertEquals(PublicChatInterest.ADDRESSED, interest(message("hi @me")))
        assertEquals(PublicChatInterest.ADDRESSED, interest(message("hi @me", sender = "me")))
        assertEquals(PublicChatInterest.NONE, interest(message("hi @meg")))
    }
}
