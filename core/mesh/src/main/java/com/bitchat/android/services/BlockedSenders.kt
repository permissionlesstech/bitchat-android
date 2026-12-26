package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.sync.GossipArchiveRestoreCoordinator

/** The block lists as they apply to public messages, whose senders show a peer ID or a Nostr key. */
internal class BlockedSenders(private val context: Context) {
    fun sent(message: BitchatMessage): Boolean {
        message.senderNostrPubkey?.let { pubkey ->
            if (blockedPubkeys().any { it.equals(pubkey, ignoreCase = true) }) return true
        }
        // A peer ID is the beginning of the fingerprint.
        val peerID = message.senderPeerID?.takeIf { it.length == 16 } ?: return false
        return GossipArchiveRestoreCoordinator.loadBlockedFingerprints(context)
            .any { it.startsWith(peerID, ignoreCase = true) }
    }

    private fun blockedPubkeys(): Set<String> =
        context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
            .getStringSet("geohash_blocked_users", emptySet())
            .orEmpty()
}
