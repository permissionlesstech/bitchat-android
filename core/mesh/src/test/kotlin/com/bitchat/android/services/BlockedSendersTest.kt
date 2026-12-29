package com.bitchat.android.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import org.junit.After
import org.junit.Assert.assertFalse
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

        assertTrue(blocked.isBlockedPeer("0123456789abcdef"))
        assertFalse(blocked.isBlockedPeer("short"))

        prefs.edit().putStringSet("blocked_users", setOf("fedcba9876543210".repeat(4))).commit()
        assertFalse(blocked.isBlockedPeer("0123456789abcdef"))
        assertTrue(blocked.isBlockedPeer("FEDCBA9876543210"))
    }

    @Test
    fun `uninitialized AppStateStore reports senders unblocked for Wear safety`() {
        AppStateStore.setConversationRepositoryForTest(null)
        assertFalse(AppStateStore.isSenderBlocked("0123456789abcdef"))
    }
}
