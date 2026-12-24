package com.bitchat.android.model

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
}
