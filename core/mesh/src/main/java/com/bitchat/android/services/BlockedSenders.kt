package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.model.BitchatMessage

/**
 * The block lists as they apply to public messages and live voice senders.
 *
 * A read failure yields `null` from [peerBlockStatus] so live voice can fail closed, while [sent]
 * returns false so an unreadable preference file never deletes completed history or affects public
 * video.
 */
internal class BlockedSenders(private val context: Context) {
    /**
     * Returns whether [peerID] is in the blocked user list: `true` if confirmed blocked,
     * `false` if confirmed unblocked (or not a 16-char peer ID), or `null` on read failure.
     */
    fun peerBlockStatus(peerID: String): Boolean? {
        if (peerID.length != 16) return false
        val blocked = readBlockedFingerprints() ?: return null
        return blocked.any { it.startsWith(peerID, ignoreCase = true) }
    }

    fun sent(message: BitchatMessage): Boolean {
        message.senderNostrPubkey?.let { pubkey ->
            if (blockedPubkeys().any { it.equals(pubkey, ignoreCase = true) }) return true
        }
        // A peer ID is the beginning of the fingerprint.
        val peerID = message.senderPeerID ?: return false
        return peerBlockStatus(peerID) == true
    }

    private fun readBlockedFingerprints(): Set<String>? = try {
        (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(BLOCKED_USERS_KEY, emptySet())
            ?: emptySet()
    } catch (_: Exception) {
        null
    }

    private fun blockedPubkeys(): Set<String> = try {
        (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(GEOHASH_BLOCKED_USERS_KEY, emptySet())
            .orEmpty()
    } catch (_: Exception) {
        emptySet()
    }

    companion object {
        private const val PREFS_NAME = "bitchat_prefs"
        private const val BLOCKED_USERS_KEY = "blocked_users"
        private const val GEOHASH_BLOCKED_USERS_KEY = "geohash_blocked_users"
    }
}
