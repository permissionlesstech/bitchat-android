package com.bitchat.android.nostr.dm

import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class NostrPeerInteropStoreLoadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val knownPeer = "a".repeat(64)
    private val newPeer = "b".repeat(64)
    private val rumorId = "c".repeat(64)

    @Test
    fun `callers wait for the background load, and a write during it keeps the stored entries`() {
        val file = folder.newFile("peer_interop.bin").also { it.delete() }
        val cipher = InMemoryConversationStorageCipher()
        NostrPeerInteropStore(file, cipher).recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, knownPeer)

        val store = NostrPeerInteropStore()
        var pendingLoad: (() -> Unit)? = null
        store.startLoading(file, cipher) { task -> pendingLoad = task }

        // A reader and a writer arrive before the file has been read.
        val readerDone = CountDownLatch(1)
        var readMode: NostrPeerWireMode? = null
        val reader = thread {
            readMode = store.mode(knownPeer)
            readerDone.countDown()
        }
        val writer = thread { store.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, newPeer) }
        assertFalse(readerDone.await(200, TimeUnit.MILLISECONDS))

        pendingLoad!!.invoke()
        reader.join(5_000)
        writer.join(5_000)

        assertEquals(NostrPeerWireMode.BITCHAT_NIP44_V2, readMode)
        val reloaded = NostrPeerInteropStore(file, cipher)
        assertEquals(NostrPeerWireMode.BITCHAT_NIP44_V2, reloaded.mode(knownPeer))
        assertEquals(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, reloaded.mode(newPeer))
    }

    @Test
    fun `own outgoing rumors persist and are cleared by panic`() {
        val file = folder.newFile("peer_interop.bin").also { it.delete() }
        val cipher = InMemoryConversationStorageCipher()
        val store = NostrPeerInteropStore(file, cipher)

        store.recordOwnOutgoingRumor(rumorId.uppercase())
        assertTrue(NostrPeerInteropStore(file, cipher).isOwnOutgoingRumor(rumorId))
        assertFalse(store.isOwnOutgoingRumor("d".repeat(64)))
        assertFalse(store.isOwnOutgoingRumor("not-an-id"))

        assertTrue(store.resetForPanic())
        assertFalse(store.isOwnOutgoingRumor(rumorId))
        assertNull(store.mode(knownPeer))
    }

    @Test
    fun `own outgoing rumors are kept for the whole replay window, not by count`() {
        val file = folder.newFile("peer_interop.bin").also { it.delete() }
        val cipher = InMemoryConversationStorageCipher()
        var now = 1_700_000_000L
        val store = NostrPeerInteropStore(file, cipher, nowSeconds = { now })
        fun id(index: Int) = "%064x".format(index)

        // A busy day: more rumors than the old count-based limit of 512.
        repeat(600) { store.recordOwnOutgoingRumor(id(it)) }
        now += 47L * 60 * 60
        store.recordOwnOutgoingRumor(id(600))

        val reloaded = NostrPeerInteropStore(file, cipher, nowSeconds = { now })
        assertTrue((0..600).all { reloaded.isOwnOutgoingRumor(id(it)) })

        // Past the retention, the first day's rumors can no longer be replayed and are dropped.
        now += 26L * 60 * 60
        store.recordOwnOutgoingRumor(id(601))
        assertFalse(store.isOwnOutgoingRumor(id(0)))
        assertTrue(store.isOwnOutgoingRumor(id(600)))
        val afterExpiry = NostrPeerInteropStore(file, cipher, nowSeconds = { now })
        assertFalse(afterExpiry.isOwnOutgoingRumor(id(599)))
        assertTrue(afterExpiry.isOwnOutgoingRumor(id(601)))
    }
}
