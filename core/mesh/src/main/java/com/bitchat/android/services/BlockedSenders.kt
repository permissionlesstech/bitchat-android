package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.sync.GossipArchiveRestoreCoordinator

/** The block lists as they apply to public messages and live media senders. */
internal class BlockedSenders(private val context: Context) {
    fun isBlockedPeer(peerID: String): Boolean {
        if (peerID.length != 16) return false
        return GossipArchiveRestoreCoordinator.loadBlockedFingerprints(context)
            .any { it.startsWith(peerID, ignoreCase = true) }
    }

    fun sent(message: BitchatMessage): Boolean {
        message.senderNostrPubkey?.let { pubkey ->
            if (blockedPubkeys().any { it.equals(pubkey, ignoreCase = true) }) return true
        }
        // A peer ID is the beginning of the fingerprint.
        return message.senderPeerID?.let(::isBlockedPeer) == true
    }

    private fun blockedPubkeys(): Set<String> =
        context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
            .getStringSet("geohash_blocked_users", emptySet())
            .orEmpty()
}
