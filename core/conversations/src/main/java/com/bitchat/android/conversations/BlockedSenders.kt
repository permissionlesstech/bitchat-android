package com.bitchat.android.conversations

import android.content.Context
import com.bitchat.android.model.BitchatMessage

/** The block lists as they apply to public messages, whose senders show a peer ID or a Nostr key. */
class BlockedSenders(private val context: Context) {
    fun sent(message: BitchatMessage): Boolean {
        message.senderNostrPubkey?.let { pubkey ->
            if (blockedPubkeys().any { it.equals(pubkey, ignoreCase = true) }) return true
        }
        // A peer ID is the beginning of the fingerprint.
        val peerID = message.senderPeerID?.takeIf { it.length == 16 } ?: return false
        return fingerprints(context)
            .any { it.startsWith(peerID, ignoreCase = true) }
    }

    private fun blockedPubkeys(): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet("geohash_blocked_users", emptySet())
            .orEmpty()

    companion object {
        private const val PREFS_NAME = "bitchat_prefs"
        private const val BLOCKED_USERS_KEY = "blocked_users"

        fun fingerprints(context: Context): Set<String> = try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getStringSet(BLOCKED_USERS_KEY, emptySet())
                ?.toSet()
                ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }
    }
}
