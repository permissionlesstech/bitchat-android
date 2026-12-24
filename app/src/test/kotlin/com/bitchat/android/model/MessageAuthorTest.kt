package com.bitchat.android.model

import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageAuthorTest {
    @Test
    fun `nothing read off the wire is taken for a line of the app`() {
        val notice = BitchatMessage.appNotice("synthetic", senderPeerID = "1122334455667788")
        assertTrue(notice.isAppNotice)

        val received = BitchatMessage.fromBinaryPayload(notice.toBinaryPayload()!!)!!

        assertEquals(notice.sender, received.sender)
        assertFalse(received.isAppNotice)
    }

    @Test
    fun `nothing read off the wire is taken for a message of ours`() {
        val mine = message("me", "geohash:s0000").copy(author = MessageAuthor.Me)

        assertFalse(BitchatMessage.fromBinaryPayload(mine.toBinaryPayload()!!)!!.isFromSelf(myPeerID))
    }

    @Test
    fun `a message is ours by who made it, whatever name or identity it went out under`() {
        val mine = message("an earlier name", "geohash:s0000").copy(author = MessageAuthor.Me)

        assertTrue(mine.isFromSelf(myPeerID))
        assertFalse(BitchatMessage.appNotice("synthetic", senderPeerID = myPeerID).isFromSelf(myPeerID))
    }

    @Test
    fun `a message stored without an author is ours by our own ID, never by a nickname`() {
        assertTrue(message("an earlier name", myPeerID.uppercase()).isFromSelf(myPeerID))
        assertFalse(message("me", "1122334455667788").isFromSelf(myPeerID))
        assertFalse(message("me", senderPeerID = null).isFromSelf(myPeerID))
    }

    private val myPeerID = "aabbccddeeff0011"

    private fun message(sender: String, senderPeerID: String?) = BitchatMessage(
        sender = sender,
        content = "synthetic",
        timestamp = Date(1_700_000_000_000L),
        senderPeerID = senderPeerID
    )
}
