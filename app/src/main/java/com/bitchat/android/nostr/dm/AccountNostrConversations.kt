package com.bitchat.android.nostr.dm

import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry

/**
 * Classifies `nostr_<16hex>` conversations that belong to the account Nostr identity, as opposed
 * to geohash (location channel) DMs, and resolves their peer's wire mode and display label.
 *
 * A conversation counts as an account DM only when [GeohashConversationRegistry] does not claim
 * it and [NostrPeerInteropStore] holds its account alias, so a geohash DM is never shown or routed
 * under the account identity.
 */
object AccountNostrConversations {
    private const val NPUB_HEAD_CHARS = 9 // "npub1" plus four data characters
    private const val NPUB_TAIL_CHARS = 4

    /**
     * The peer's 64-hex pubkey if [peerID] is an account-mailbox conversation, else null.
     *
     * A saved contact's conversation is keyed by its `contact_…` ID rather than the `nostr_…`
     * alias, so it is reached through the contact's Nostr key ([contactNostrPubkey]). That key
     * counts only if this account recorded an account alias for exactly it, and no location
     * channel claims the alias.
     */
    fun pubkeyHex(
        peerID: String,
        conversationID: String = ContactDirectory.canonicalConversationId(peerID),
        store: NostrPeerInteropStore = NostrPeerInteropStore.shared,
        contactNostrPubkey: (String) -> String? = { ContactDirectory.resolve(it).nostrPubkey }
    ): String? {
        if (isGeohashConversation(peerID, conversationID)) return null
        store.accountDmPubkey(conversationID)?.let { return it }
        store.accountDmPubkey(peerID)?.let { return it }
        if (!ContactDirectory.isContactConversationID(conversationID)) return null
        val contactKey = runCatching { contactNostrPubkey(conversationID) }.getOrNull()
            ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?: return null
        val alias = "nostr_${contactKey.take(16)}"
        if (GeohashConversationRegistry.get(alias) != null) return null
        return store.accountDmPubkey(alias)?.takeIf { it.equals(contactKey, ignoreCase = true) }
    }

    /**
     * True when this contact speaks plain NIP-17 (Damus, Amethyst, Primal and similar clients):
     * no BitChat framing, receipts, favorites or private media reach them.
     */
    fun isStandardNip17Plaintext(
        peerID: String,
        conversationID: String = ContactDirectory.canonicalConversationId(peerID),
        store: NostrPeerInteropStore = NostrPeerInteropStore.shared
    ): Boolean {
        return wireMode(peerID, conversationID, store) == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT
    }

    /** True once this contact has written to us from BitChat, so private media reaches them too. */
    fun usesBitchat(
        peerID: String,
        conversationID: String = ContactDirectory.canonicalConversationId(peerID),
        store: NostrPeerInteropStore = NostrPeerInteropStore.shared
    ): Boolean = wireMode(peerID, conversationID, store).let {
        it != null && it != NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT
    }

    private fun wireMode(
        peerID: String,
        conversationID: String,
        store: NostrPeerInteropStore
    ): NostrPeerWireMode? {
        if (isGeohashConversation(peerID, conversationID)) return null
        val pubkeyHex = pubkeyHex(peerID, conversationID, store)
            ?: ContactDirectory.resolve(conversationID).nostrPubkey
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?: return null
        return store.mode(pubkeyHex)
    }

    /**
     * Abbreviated bech32 key such as `npub1abcd…wxyz`, the label for an account Nostr peer that
     * has no BitChat nickname. Null if [pubkeyHex] is not a 32-byte hex key.
     */
    fun shortNpub(pubkeyHex: String): String? {
        val bytes = ContactIdentityResolver.nostrPubkeyHex(pubkeyHex)
            ?.let(ContactIdentityResolver::bytesFromHex)
            ?.takeIf { it.size == 32 }
            ?: return null
        val npub = runCatching { Bech32.encode("npub", bytes) }.getOrNull() ?: return null
        return npub.take(NPUB_HEAD_CHARS) + "…" + npub.takeLast(NPUB_TAIL_CHARS)
    }

    private fun isGeohashConversation(peerID: String, conversationID: String): Boolean =
        GeohashConversationRegistry.get(peerID) != null ||
            GeohashConversationRegistry.get(conversationID) != null
}
