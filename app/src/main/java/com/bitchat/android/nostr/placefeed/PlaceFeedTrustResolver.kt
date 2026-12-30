package com.bitchat.android.nostr.placefeed

import android.content.Context
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.nostr.Bech32
import com.bitchat.android.nostr.protocol.hexToByteArray

/**
 * Resolves local trust status for Place Feed author Nostr pubkeys using existing
 * verified fingerprints and favorite contact associations.
 */
object PlaceFeedTrustResolver {

    @Volatile
    private var cachedIdentityManager: SecureIdentityStateManager? = null

    private fun identityManager(context: Context): SecureIdentityStateManager {
        return cachedIdentityManager ?: synchronized(this) {
            cachedIdentityManager ?: SecureIdentityStateManager(context.applicationContext).also {
                cachedIdentityManager = it
            }
        }
    }

    fun trustForPubkey(context: Context, pubkeyHex: String): PlaceFeedAuthorTrust {
        val normalized = pubkeyHex.trim().lowercase()
        if (normalized.length != 64) return PlaceFeedAuthorTrust.NONE
        return try {
            val favorites = FavoritesPersistenceService.shared
            val npub = runCatching {
                Bech32.encode("npub", normalized.hexToByteArray())
            }.getOrNull()

            val noiseKey = favorites.findNoiseKey(normalized)
                ?: npub?.let { favorites.findNoiseKey(it) }
                ?: return PlaceFeedAuthorTrust.NONE

            val manager = identityManager(context)
            val fingerprint = manager.generateFingerprint(noiseKey)
            when {
                manager.isVerifiedFingerprint(fingerprint) -> PlaceFeedAuthorTrust.VERIFIED
                // A stored Nostr association alone is not a favorite: relationships are also
                // created (and kept after unfavoriting) with isFavorite = false.
                favorites.getFavoriteStatus(noiseKey)?.isFavorite == true -> PlaceFeedAuthorTrust.FAVORITE
                else -> PlaceFeedAuthorTrust.NONE
            }
        } catch (_: Exception) {
            PlaceFeedAuthorTrust.NONE
        }
    }
}
