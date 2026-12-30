package com.bitchat.android.nostr

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bitchat.android.conversations.AndroidConversationStorageCipher
import com.bitchat.android.nostr.dm.NostrPeerInteropStore
import com.bitchat.android.nostr.dm.NostrPeerWireMode
import com.bitchat.android.nostr.protocol.Nip44v2
import com.bitchat.android.nostr.protocol.NostrCrypto
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.protocol.hexToByteArray
import com.bitchat.android.nostr.protocol.toHexString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Live Android runtime verification of NIP-44 v2, NIP-17/59, Kind 10050, and
 * Android Keystore-backed encrypted persistence + cryptographic panic wipe for
 * [NostrPeerInteropStore].
 */
@RunWith(AndroidJUnit4::class)
class NostrNip17InteropInstrumentedTest {

    @Test
    fun nip44v2AndNip17Kind10050WorkOnAndroidRuntime() {
        val sec1Hex = "0000000000000000000000000000000000000000000000000000000000000001"
        val sec2Hex = "0000000000000000000000000000000000000000000000000000000000000002"
        val pub2Hex = NostrCrypto.derivePublicKey(sec2Hex)
        val convKey = Nip44v2.conversationKey(sec1Hex, pub2Hex)
        assertEquals(
            "c41c775356fd92eadc63ff5a0dc1da211b268cbea22316767095b2871ea1412d",
            convKey.toHexString()
        )

        val nonce =
            "0000000000000000000000000000000000000000000000000000000000000001".hexToByteArray()
        val expected =
            "AgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABee0G5VSK0/9YypIObAtDKfYEAjD35uVkHyB0F4DwrcNaCXlCWZKaArsGrY6M9wnuTMxWfp1RTN9Xga8no+kF5Vsb"
        assertEquals(expected, Nip44v2.encrypt("a", convKey, nonce))
        assertEquals("a", Nip44v2.decrypt(expected, convKey))

        val alice = NostrIdentity.generate()
        val bob = NostrIdentity.generate()
        val nip17Wrap = NostrProtocol.createNip17PrivateMessage(
            content = "Synthetic NIP-17 payload on Android",
            recipientPubkey = bob.publicKeyHex,
            senderIdentity = alice
        )
        val opened = NostrProtocol.decryptPrivateMessageDetailed(nip17Wrap, bob)
        assertNotNull(opened)
        assertEquals("Synthetic NIP-17 payload on Android", opened!!.content)
        assertEquals(alice.publicKeyHex, opened.senderPubkey)
        assertEquals(NostrProtocol.EnvelopeFormat.NIP44_V2, opened.format)

        val relayListEvent = NostrProtocol.createDmRelayListEvent(
            relayUrls = listOf(
                "wss://relay-alpha.example.org",
                "wss://127.0.0.1",
                "ws://insecure.example.org"
            ),
            senderIdentity = alice
        )
        assertEquals(
            listOf("wss://relay-alpha.example.org"),
            NostrProtocol.parseDmRelayList(relayListEvent)
        )
    }

    @Test
    fun peerInteropStoreEncryptsWithAndroidKeystoreAndWipesOnPanic() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString().replace("-", "").take(12)
        val dir = File(context.noBackupFilesDir, "nostr_interop_test_$suffix")
        val file = File(dir, "peer_interop.bin")
        val keyAlias = "bitchat_nostr_interop_test_$suffix"
        val cipher = AndroidConversationStorageCipher(keyAlias)

        try {
            val store = NostrPeerInteropStore(file, cipher)
            val peer = NostrIdentity.generate()
            val convKey = "nostr_${peer.publicKeyHex.take(16)}"
            val relays = listOf("wss://peer-inbox.example.org")

            store.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, peer.publicKeyHex)
            store.recordAccountDmAlias(convKey, peer.publicKeyHex)
            store.recordDmRelays(relays, peer.publicKeyHex)

            // File must exist and must NOT contain plaintext pubkey or relay URL on disk.
            assertTrue(file.exists())
            val rawBytes = file.readBytes()
            val rawText = String(rawBytes, Charsets.ISO_8859_1)
            assertFalse(rawText.contains(peer.publicKeyHex))
            assertFalse(rawText.contains("peer-inbox.example.org"))

            // Re-open with a fresh store instance using the same Android Keystore alias.
            val reloaded = NostrPeerInteropStore(file, AndroidConversationStorageCipher(keyAlias))
            assertEquals(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, reloaded.mode(peer.publicKeyHex))
            assertEquals(peer.publicKeyHex, reloaded.accountDmPubkey(convKey))
            assertEquals(relays, reloaded.dmRelays(peer.publicKeyHex))

            // Panic wipe destroys Keystore key, deletes file, and clears memory.
            assertTrue(reloaded.resetForPanic())
            assertFalse(file.exists())
            assertNull(reloaded.mode(peer.publicKeyHex))
            assertNull(reloaded.accountDmPubkey(convKey))
            assertTrue(reloaded.dmRelays(peer.publicKeyHex).isEmpty())

            // Re-opening after panic wipe yields an empty store.
            val postWipe = NostrPeerInteropStore(file, AndroidConversationStorageCipher(keyAlias))
            assertNull(postWipe.mode(peer.publicKeyHex))
            assertTrue(postWipe.allModes().isEmpty())
            assertArrayEquals(emptyArray(), postWipe.dmRelays(peer.publicKeyHex).toTypedArray())
        } finally {
            runCatching { cipher.destroyKey() }
            dir.deleteRecursively()
        }
    }
}
