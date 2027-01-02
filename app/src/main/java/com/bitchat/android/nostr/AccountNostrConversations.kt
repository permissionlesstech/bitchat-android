package com.bitchat.android.nostr

import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver

/**
 * Classifies account Nostr conversations (`nostr_<16hex>`, `nostr_<64hex>`, and saved `contact_…`),
 * as opposed to geohash (location channel) DMs, and resolves their peer's wire mode and display label.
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
     * counts only if this account recorded an account alias (`nostr_<16hex>` or `nostr_<64hex>`)
     * for exactly it.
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
        return store.accountDmPubkey(alias)?.takeIf { it.equals(contactKey, ignoreCase = true) }
            ?: store.accountDmPubkey("nostr_$contactKey")?.takeIf { it.equals(contactKey, ignoreCase = true) }
    }

    /**
     * Picks the account DM alias key for [pubkeyHex]: defaults to `nostr_<16hex>` and sticks to
     * disjoint `nostr_<64hex>` whenever a legacy geohash entry or another account peer claims the
     * 16-hex prefix, or when a `nostr_<64hex>` alias is already recorded for this peer.
     */
    fun selectAliasKey(
        pubkeyHex: String,
        store: NostrPeerInteropStore = NostrPeerInteropStore.shared
    ): String {
        val normalized = pubkeyHex.trim().lowercase()
        val shortAlias = "nostr_${normalized.take(16)}"
        val fullAlias = "nostr_$normalized"
        val existingOwner = store.accountDmPubkey(shortAlias)
        val useFullAlias = GeohashConversationRegistry.get(shortAlias) != null ||
            (existingOwner != null && !existingOwner.equals(normalized, ignoreCase = true)) ||
            store.accountDmPubkey(fullAlias) != null
        return if (useFullAlias) fullAlias else shortAlias
    }

    /**
     * Account alias keys (`nostr_<64hex>`, plus `nostr_<16hex>` only when not claimed by a legacy
     * geohash conversation and owned by exactly [pubkeyHex]).
     */
    fun accountAliasesForPubkey(
        pubkeyHex: String,
        store: NostrPeerInteropStore = NostrPeerInteropStore.shared
    ): List<String> {
        val normalized = ContactIdentityResolver.nostrPubkeyHex(pubkeyHex) ?: return emptyList()
        val shortAlias = "nostr_${normalized.take(16)}"
        return buildList(2) {
            if (GeohashConversationRegistry.get(shortAlias) == null &&
                store.accountDmPubkey(shortAlias)?.equals(normalized, ignoreCase = true) == true
            ) {
                add(shortAlias)
            }
            add("nostr_$normalized")
        }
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
