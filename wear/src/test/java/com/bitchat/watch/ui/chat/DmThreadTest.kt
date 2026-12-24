package com.bitchat.watch.ui.chat

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.BitchatMessage
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Test

class DmThreadTest {
    @Test
    fun privateThreadReturnsDirectMessagesForPeerId() {
        val peerId = "0123456789abcdef"
        val msg = BitchatMessage(
            id = "m1",
            sender = "alice",
            content = "hello",
            timestamp = Date(1_000L),
            isPrivate = true,
            senderPeerID = peerId,
        )
        val thread = AppStateStore.privateThread(peerId, mapOf(peerId to listOf(msg)))
        assertEquals(listOf("m1"), thread.map { it.id })
    }

    @Test
    fun privateThreadDeduplicatesAndOrdersMessagesByTimestamp() {
        val peerId = "0123456789abcdef"
        val m1 = BitchatMessage(id = "m1", sender = "alice", content = "first", timestamp = Date(1_000L), isPrivate = true, senderPeerID = peerId)
        val m2 = BitchatMessage(id = "m2", sender = "me", content = "second", timestamp = Date(2_000L), isPrivate = true, senderPeerID = "fedcba9876543210")
        val thread = AppStateStore.privateThread(
            peerId,
            mapOf(
                peerId to listOf(m2, m1),
                peerId.uppercase() to listOf(m1),
            )
        )
        assertEquals(listOf("m1", "m2"), thread.map { it.id })
    }
}
