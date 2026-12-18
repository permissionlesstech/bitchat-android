package com.bitchat.android.nostr

import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver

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

    /** The peer's 64-hex pubkey if [peerID] is an account-mailbox conversation, else null. */
    fun pubkeyHex(
        peerID: String,
        conversationID: String = ContactDirectory.canonicalConversationId(peerID),
        store: NostrPeerInteropStore = NostrPeerInteropStore.shared
    ): String? {
        if (isGeohashConversation(peerID, conversationID)) return null
        return store.accountDmPubkey(conversationID) ?: store.accountDmPubkey(peerID)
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
        if (isGeohashConversation(peerID, conversationID)) return false
        val pubkeyHex = pubkeyHex(peerID, conversationID, store)
            ?: ContactDirectory.resolve(conversationID).nostrPubkey
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?: return false
        return store.mode(pubkeyHex) == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT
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
