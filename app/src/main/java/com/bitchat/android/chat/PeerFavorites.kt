package com.bitchat.android.chat

import android.util.Log
import com.bitchat.android.identity.PeerFingerprintManager
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess

/** Marks people as favorites by the fingerprint of their mesh identity. */
internal class PeerFavorites(
    private val state: ChatState,
    private val dataManager: DataManager,
    private val fingerprintManager: PeerFingerprintManager,
    private val favoritesAccess: FavoritesAccess
) {
    private companion object {
        const val TAG = "PeerFavorites"
    }

    fun canFavorite(peerID: String): Boolean = favoriteFingerprint(peerID) != null

    fun toggleFavorite(peerID: String) {
        val fingerprint = favoriteFingerprint(peerID)
        if (fingerprint == null) {
            Log.w(TAG, "toggleFavorite: no fingerprint for peerID=$peerID; ignoring toggle")
            return
        }

        Log.d(TAG, "toggleFavorite called for peerID: $peerID, fingerprint: $fingerprint")

        val wasFavorite = dataManager.isFavorite(fingerprint)
        Log.d(TAG, "Current favorite status: $wasFavorite")

        val currentFavorites = state.getFavoritePeersValue()
        Log.d(TAG, "Current UI state favorites: $currentFavorites")

        if (wasFavorite) {
            dataManager.removeFavorite(fingerprint)
            Log.d(TAG, "Removed from favorites: $fingerprint")
        } else {
            dataManager.addFavorite(fingerprint)
            Log.d(TAG, "Added to favorites: $fingerprint")
        }

        // Always update state to trigger UI refresh - create new set to ensure change detection
        val newFavorites = dataManager.favoritePeers.toSet()
        state.setFavoritePeers(newFavorites)

        Log.d(TAG, "Force updated favorite peers state. New favorites: $newFavorites")
        Log.d(TAG, "All peer fingerprints: ${fingerprintManager.getAllPeerFingerprints()}")
    }

    fun isFavorite(peerID: String): Boolean {
        val fingerprint = favoriteFingerprint(peerID)

        if (fingerprint != null && dataManager.isFavorite(fingerprint)) {
            Log.d(TAG, "isFavorite check: peerID=$peerID, fingerprint=$fingerprint, result=true")
            return true
        }

        val persistedFavorite = try {
            favoritesAccess.current.getFavoriteStatus(peerID)?.isFavorite == true
        } catch (_: Exception) {
            false
        }
        Log.d(TAG, "isFavorite check: peerID=$peerID, fingerprint=$fingerprint, result=$persistedFavorite")
        return persistedFavorite
    }

    /** The fingerprint a favorite is stored under. Someone met only over Nostr has none. */
    private fun favoriteFingerprint(peerID: String): String? =
        fingerprintManager.getFingerprintForPeer(peerID)
            ?: ContactIdentityResolver.fingerprintFromContactConversationId(
                ContactDirectory.canonicalConversationId(peerID)
            )
            ?: if (ContactIdentityResolver.isNoiseKeyHex(peerID)) {
                ContactIdentityResolver.bytesFromHex(peerID)?.let(ContactIdentityResolver::fingerprintHex)
            } else {
                null
            }
}
