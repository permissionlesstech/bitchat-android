package com.bitchat.android.nostr.dm

import com.bitchat.android.nostr.geohash.GeohashRepository

/** Names shown for the authors of received Nostr DMs. */
internal class NostrDmSenderNames(
    private val contactNameProvider: (String) -> String?,
    private val repo: GeohashRepository
) {
    /**
     * Account DMs from a known contact carry that contact's nickname; the geohash display name is
     * scoped to location channels and is "anon" for anyone who never posted in one. Geohash DMs
     * use per-geohash identities, so they keep the geohash name.
     */
    fun senderDisplayName(conversationID: String, senderPubkey: String, geohash: String): String {
        if (geohash.isEmpty()) {
            contactNameProvider(conversationID)?.takeIf { it.isNotBlank() }?.let { return it }
            // Geohash nicknames ("anon#…") belong to location personas, never to the account
            // identity, so an unnamed account peer is labelled by its own key.
            AccountNostrConversations.shortNpub(senderPubkey)?.let { return it }
        }
        return repo.displayNameForNostrPubkeyUI(senderPubkey)
    }
}
