package com.bitchat.android.services

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class BlockedSendersTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val message = BitchatMessage(sender = "alice", content = "hi", timestamp = Date(0))

    @After
    fun tearDown() {
        context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).edit()
            .remove("blocked_users")
            .remove("geohash_blocked_users")
            .commit()
        AppStateStore.setConversationRepositoryForTest(null)
    }

    @Test
    fun `a blocked fingerprint covers the peer ID and a blocked key the bridged messages`() {
        val fingerprint = "0123456789abcdef".repeat(4)
        val pubkey = "ab".repeat(32)
        context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE).edit()
            .putStringSet("blocked_users", setOf(fingerprint))
            .putStringSet("geohash_blocked_users", setOf(pubkey))
            .commit()
        val blocked = BlockedSenders(context)

        assertTrue(blocked.sent(message.copy(senderPeerID = "0123456789ABCDEF")))
        assertTrue(blocked.sent(message.copy(senderPeerID = "bridge:abababababababab", senderNostrPubkey = pubkey)))
        assertFalse(blocked.sent(message.copy(senderPeerID = "fedcba9876543210")))
        assertFalse(blocked.sent(message.copy(senderPeerID = "0")))
        assertFalse(blocked.sent(message))
    }

    @Test
    fun `peer checks match case-insensitively, ignore short entries, and reflect updates`() {
        val prefs = context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
        prefs.edit().putStringSet("blocked_users", setOf("0123456789ABCDEF".repeat(4), "short")).commit()
        val blocked = BlockedSenders(context)

        assertEquals(true, blocked.peerBlockStatus("0123456789abcdef"))
        assertEquals(false, blocked.peerBlockStatus("short"))

        prefs.edit().putStringSet("blocked_users", setOf("fedcba9876543210".repeat(4))).commit()
        assertEquals(false, blocked.peerBlockStatus("0123456789abcdef"))
        assertEquals(true, blocked.peerBlockStatus("FEDCBA9876543210"))
    }

    @Test
    fun `read failure returns null without confirming block, deleting history, or refusing video`() {
        val peerID = "0123456789abcdef"
        val fingerprint = peerID.repeat(4)
        val streamID = "0102030405060708"
        val prefs = context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
        prefs.edit().putStringSet("blocked_users", emptySet()).commit()
        var shouldThrow = true
        val wrapper = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (name == "bitchat_prefs" && shouldThrow) throw IllegalStateException("prefs unavailable")
                return super.getSharedPreferences(name, mode)
            }
        }
        AppStateStore.initializeBlockedSenders(wrapper)

        assertNull(AppStateStore.senderBlockStatus(peerID))
        assertFalse(BlockedSenders(wrapper).sent(message.copy(senderPeerID = peerID)))
        assertFalse(AppStateStore.refusesPublicStream(peerID, BitchatMessageType.Video, streamID))

        shouldThrow = false
        assertEquals(false, AppStateStore.senderBlockStatus(peerID))
        assertFalse(AppStateStore.refusesPublicStream(peerID, BitchatMessageType.Video, streamID))

        prefs.edit().putStringSet("blocked_users", setOf(fingerprint)).commit()
        assertEquals(true, AppStateStore.senderBlockStatus(peerID))
        assertTrue(AppStateStore.refusesPublicStream(peerID, BitchatMessageType.Video, streamID))
    }

    @Test
    fun `uninitialized AppStateStore reports senders unblocked for Wear safety`() {
        AppStateStore.setConversationRepositoryForTest(null)
        assertEquals(false, AppStateStore.senderBlockStatus("0123456789abcdef"))
    }
}
