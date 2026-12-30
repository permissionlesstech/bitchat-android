package com.bitchat.android.mesh

import android.content.Context
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.favorites.FavoritesPersistenceService

/** Bind the Nostr alias only after Noise proves possession of the advertised static key. */
fun meshEncryptionService(context: Context): EncryptionService =
    EncryptionService(context) { peerID, remoteStaticKey ->
        try {
            val favorites = FavoritesPersistenceService.shared
            favorites.findNostrPubkey(remoteStaticKey)?.let { npub ->
                favorites.updateNostrPublicKeyForPeerID(peerID, npub)
            }
        } catch (_: Exception) {
            // Background sessions may precede favorites initialization.
        }
    }
