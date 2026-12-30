package com.bitchat.android.nostr

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AccountNostrConversationsTest {
    // Public key of the synthetic secret key 0x…02; not tied to any real account.
    private val pubkeyHex = "c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
    private val convKey = "nostr_${pubkeyHex.take(16)}"
    private val store = NostrPeerInteropStore()

    @After
    fun tearDown() {
        GeohashConversationRegistry.clear()
    }

    @Test
    fun `account alias resolves to the peer pubkey`() {
        store.recordAccountDmAlias(convKey, pubkeyHex)

        assertEquals(pubkeyHex, AccountNostrConversations.pubkeyHex(convKey, convKey, store))
    }

    @Test
    fun `geohash conversation is never treated as an account DM`() {
        store.recordAccountDmAlias(convKey, pubkeyHex)
        store.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, pubkeyHex)
        GeohashConversationRegistry.set(convKey, "u4pruy", pubkeyHex)

        assertNull(AccountNostrConversations.pubkeyHex(convKey, convKey, store))
        assertFalse(AccountNostrConversations.isStandardNip17Plaintext(convKey, convKey, store))
    }

    @Test
    fun `standard NIP-17 contact is recognised only after its mode is recorded`() {
        store.recordAccountDmAlias(convKey, pubkeyHex)
        store.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, pubkeyHex)
        assertFalse(AccountNostrConversations.isStandardNip17Plaintext(convKey, convKey, store))

        store.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, pubkeyHex)
        assertTrue(AccountNostrConversations.isStandardNip17Plaintext(convKey, convKey, store))
        assertFalse(AccountNostrConversations.usesBitchat(convKey, convKey, store))

        store.recordMode(NostrPeerWireMode.BITCHAT_NIP44_V2, pubkeyHex)
        assertTrue(AccountNostrConversations.usesBitchat(convKey, convKey, store))
    }

    @Test
    fun `saved contact conversation reaches the account alias recorded for its Nostr key`() {
        // A non-mutual favorite's DM is shown under its contact ID, not the nostr_ alias.
        val contactID = "contact_" + "ab".repeat(32)
        val npub = Bech32.encode("npub", pubkeyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        val contactKey: (String) -> String? = { id -> npub.takeIf { id == contactID } }

        // Nothing until this account has recorded an alias for that key.
        assertNull(AccountNostrConversations.pubkeyHex(contactID, contactID, store, contactKey))

        store.recordAccountDmAlias(convKey, pubkeyHex)
        assertEquals(pubkeyHex, AccountNostrConversations.pubkeyHex(contactID, contactID, store, contactKey))

        // A pre-upgrade legacy geohash entry does not break a saved contact's account route,
        // while a self-describing geohash DM ID is never treated as an account DM.
        GeohashConversationRegistry.set(convKey, "zzzzzz", pubkeyHex)
        assertEquals(pubkeyHex, AccountNostrConversations.pubkeyHex(contactID, contactID, store, contactKey))
        val geoDmId = "nostr_geo_zzzzzz_${pubkeyHex.lowercase()}"
        assertNull(AccountNostrConversations.pubkeyHex(geoDmId, geoDmId, store, contactKey))

        // Full-alias selection stays sticky even after legacy geohash cleanup, and alias expansion
        // omits the short alias while a legacy geohash entry claims it.
        val fullAlias = "nostr_$pubkeyHex"
        assertEquals(fullAlias, AccountNostrConversations.selectAliasKey(pubkeyHex, store))
        assertEquals(listOf(fullAlias), AccountNostrConversations.accountAliasesForPubkey(pubkeyHex, store))
        store.recordAccountDmAlias(fullAlias, pubkeyHex)
        GeohashConversationRegistry.remove(convKey)
        assertEquals(fullAlias, AccountNostrConversations.selectAliasKey(pubkeyHex, store))
        assertEquals(listOf(convKey, fullAlias), AccountNostrConversations.accountAliasesForPubkey(pubkeyHex, store))
    }

    @Test
    fun `short npub keeps the bech32 head and tail`() {
        val full = Bech32.encode("npub", pubkeyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())

        val short = AccountNostrConversations.shortNpub(pubkeyHex)

        assertEquals(full.take(9) + "…" + full.takeLast(4), short)
    }

    @Test
    fun `short npub rejects malformed keys`() {
        assertNull(AccountNostrConversations.shortNpub("not-a-key"))
        assertNull(AccountNostrConversations.shortNpub(pubkeyHex.take(62)))
    }
}
