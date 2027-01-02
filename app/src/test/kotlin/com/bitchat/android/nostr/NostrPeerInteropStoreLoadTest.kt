package com.bitchat.android.nostr

import com.bitchat.android.services.ConversationStorageCipher
import com.bitchat.android.services.InMemoryConversationStorageCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.AEADBadTagException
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

    @Test
    fun `account ownership reports unavailable on read or keystore error, not on corrupt file`() {
        val missing = folder.newFile("missing_interop.bin").also { it.delete() }
        val cipher = InMemoryConversationStorageCipher()
        assertTrue(NostrPeerInteropStore(missing, cipher).isAccountOwnershipLoaded())

        // Unreadable path (directory) triggers IOException during load.
        val unreadableDir = folder.newFolder("unreadable_interop_dir")
        assertFalse(NostrPeerInteropStore(unreadableDir, cipher).isAccountOwnershipLoaded())

        val sealedFile = folder.newFile("sealed_interop.bin").also { it.delete() }
        NostrPeerInteropStore(sealedFile, cipher).recordAccountDmAlias("nostr_${knownPeer.take(16)}", knownPeer)

        var decryptAvailable = false
        val flakyCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray) =
                cipher.encrypt(plaintext, associatedData)
            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                if (!decryptAvailable) throw IllegalStateException("keystore unavailable")
                return cipher.decrypt(envelope, associatedData)
            }
            override fun destroyKey() = Unit
        }
        val lockedStore = NostrPeerInteropStore(sealedFile, flakyCipher)
        assertFalse(lockedStore.isAccountOwnershipLoaded())
        // While disk load still fails, writes update memory without clobbering the unread sealed file.
        lockedStore.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, newPeer)
        lockedStore.recordAccountDmAlias("nostr_${newPeer.take(16)}", newPeer)
        val beforeRecovery = NostrPeerInteropStore(sealedFile, cipher)
        assertTrue(beforeRecovery.hasExplicitAccountAlias("nostr_${knownPeer.take(16)}"))
        assertFalse(beforeRecovery.hasExplicitAccountAlias("nostr_${newPeer.take(16)}"))

        // Once decryption recovers, the next write reloads and merges prior entries before persisting.
        decryptAvailable = true
        lockedStore.recordDmRelays(listOf("wss://relay.example.com"), newPeer)
        assertTrue(lockedStore.isAccountOwnershipLoaded())
        val afterRecovery = NostrPeerInteropStore(sealedFile, cipher)
        assertTrue(afterRecovery.isAccountOwnershipLoaded())
        assertTrue(afterRecovery.hasExplicitAccountAlias("nostr_${knownPeer.take(16)}"))
        assertTrue(afterRecovery.hasExplicitAccountAlias("nostr_${newPeer.take(16)}"))
        assertEquals(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, afterRecovery.mode(newPeer))

        val corruptCipher = object : ConversationStorageCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray) = plaintext
            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
                throw AEADBadTagException("corrupt tag")
            override fun destroyKey() = Unit
        }
        assertTrue(NostrPeerInteropStore(sealedFile, corruptCipher).isAccountOwnershipLoaded())
    }
}
