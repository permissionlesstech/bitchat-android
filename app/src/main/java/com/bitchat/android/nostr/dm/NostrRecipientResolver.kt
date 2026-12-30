package com.bitchat.android.nostr.dm

import android.util.Log
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.identity.ContactIdentityResolver

/** Finds the Nostr key of a peer among account DMs, contacts and favorites. */
internal class NostrRecipientResolver(private val peerInteropStore: NostrPeerInteropStore) {
    private companion object {
        const val TAG = "NostrTransport"
    }

    /**
     * Resolve Nostr public key for a peer ID
     */
    fun resolveNostrPublicKey(peerID: String): String? {
        try {
            peerInteropStore.accountDmPubkey(peerID)?.let { return it }

            ContactDirectory.resolve(peerID).nostrPubkey?.let { return it }

            com.bitchat.android.favorites.FavoritesPersistenceService.shared.findNostrPubkeyForPeerID(peerID)?.let { return it }

            if (ContactIdentityResolver.isNoiseKeyHex(peerID)) {
                val noiseKey = ContactIdentityResolver.bytesFromHex(peerID) ?: return null
                val favoriteStatus = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(noiseKey)
                if (favoriteStatus?.peerNostrPublicKey != null) return favoriteStatus.peerNostrPublicKey
            }

            if (ContactIdentityResolver.isMeshPeerId(peerID)) {
                val fallbackStatus = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(peerID)
                return fallbackStatus?.peerNostrPublicKey
            }

            return null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resolve Nostr public key for $peerID: ${e.message}")
            return null
        }
    }
}
