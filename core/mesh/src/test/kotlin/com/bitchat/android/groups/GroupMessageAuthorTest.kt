package com.bitchat.android.groups

import com.bitchat.android.model.BitchatMessage
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupMessageAuthorTest {

    private val alice = TestPerson(1).member()
    private val bob = TestPerson(2).member()
    private val group = BitchatGroup(
        groupID = ByteArray(16) { 7 },
        name = "crew",
        epoch = 1,
        members = listOf(alice, bob),
        creatorFingerprint = alice.fingerprint
    )

    private fun sentBy(senderPeerID: String?) =
        BitchatMessage(sender = "alice", content = "hi", timestamp = Date(0), senderPeerID = senderPeerID)

    @Test
    fun `finds the member by their fingerprint and not by their name`() {
        val id = bob.fingerprint.take(BitchatGroup.SENDER_ID_LENGTH)

        assertEquals(bob, group.memberWhoSent(sentBy(id)))
    }

    @Test
    fun `anything else belongs to no member`() {
        assertNull(group.memberWhoSent(sentBy(null)))
        assertNull(group.memberWhoSent(sentBy("")))
        assertNull(group.memberWhoSent(sentBy(bob.fingerprint.take(4))))
        assertNull(group.memberWhoSent(sentBy("0".repeat(BitchatGroup.SENDER_ID_LENGTH))))
    }
}
