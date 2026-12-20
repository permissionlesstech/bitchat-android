package com.bitchat.android.services

import com.bitchat.android.model.BitchatMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import java.util.Date

class ReactionNotificationPolicyTest {
    // One person, reached once through a mesh alias and once through their contact conversation.
    private val noiseKeyAlias = "01".repeat(32)
    private val contactID = ContactIdentityResolver.contactConversationIdForNoiseKey(ByteArray(32) { 1 })

    // A store of its own per test, as the identity scope gives each identity.
    private val store = TestMeshStores(mock()).appStateStore

    @Before
    fun setUp() {
        store.setNickname(MY_NICKNAME)
    }

    @Test
    fun `ordinary messages and new reactions notify`() {
        val text = arrive(contactID, "hello", "m1")
        val reaction = arrive(contactID, "[react:abcd1234:👍]", "r1")

        assertTrue(ReactionNotificationPolicy.shouldNotify(text, MY_PEER_ID, store))
        assertTrue(ReactionNotificationPolicy.shouldNotify(reaction, MY_PEER_ID, store))
    }

    @Test
    fun `taking a reaction back over another transport stays silent`() {
        arrive(contactID, "[react:abcd1234:👍]", "r1")
        val removal = arrive(noiseKeyAlias, "[react:abcd1234:👍]", "r2")

        assertFalse(ReactionNotificationPolicy.shouldNotify(removal, MY_PEER_ID, store))
    }

    @Test
    fun `the same emoji from this user does not silence theirs`() {
        store.addPrivateMessage(
            contactID,
            message("[react:abcd1234:👍]", "mine", sender = MY_NICKNAME, senderPeerID = "0000000000000099")
        )
        val theirs = arrive(contactID, "[react:abcd1234:👍]", "r1")

        assertTrue(ReactionNotificationPolicy.shouldNotify(theirs, MY_PEER_ID, store))
    }

    /** Stores an incoming message the way transports do before asking whether to notify. */
    private fun arrive(senderPeerID: String, content: String, id: String): BitchatMessage =
        message(content, id, sender = "synthetic-peer", senderPeerID = senderPeerID)
            .also { store.addPrivateMessage(senderPeerID, it) }

    private fun message(content: String, id: String, sender: String, senderPeerID: String) =
        BitchatMessage(
            id = id,
            sender = sender,
            content = content,
            timestamp = Date(1),
            isPrivate = true,
            senderPeerID = senderPeerID
        )

    private companion object {
        const val MY_PEER_ID = "00000000000000aa"
        const val MY_NICKNAME = "synthetic-self"
    }
}
