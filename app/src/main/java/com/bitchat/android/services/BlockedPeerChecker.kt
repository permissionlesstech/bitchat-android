package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.identity.PeerFingerprintManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.nostr.dm.AccountNostrConversations

/** Looks a peer up in the saved block lists, by every fingerprint and Nostr key known for it. */
internal object BlockedPeerChecker {
    fun isPeerBlocked(context: Context, peerID: String, mesh: MeshService): Boolean {
        return runCatching {
            val prefs = context.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
            val blockedFingerprints = prefs.getStringSet("blocked_users", emptySet()).orEmpty()
            val blockedNostrPubkeys = prefs.getStringSet("geohash_blocked_users", emptySet()).orEmpty()
            if (blockedFingerprints.isEmpty() && blockedNostrPubkeys.isEmpty()) return false

            if (blockedFingerprints.isNotEmpty()) {
                val resolution = runCatching { ContactDirectory.resolve(peerID) }.getOrNull()
                val candidateFingerprints = buildSet {
                    runCatching { PeerFingerprintManager.getInstance().getFingerprintForPeer(peerID) }
                        .getOrNull()?.let { add(it.lowercase()) }
                    resolution?.conversationID?.let {
                        ContactIdentityResolver.fingerprintFromContactConversationId(it)
                    }?.let { add(it.lowercase()) }
                    ContactIdentityResolver.fingerprintFromContactConversationId(peerID)
                        ?.let { add(it.lowercase()) }
                    resolution?.noisePublicKey?.let {
                        add(ContactIdentityResolver.fingerprintHex(it).lowercase())
                    }
                    runCatching { mesh.getPeerInfo(peerID)?.noisePublicKey }.getOrNull()?.let {
                        add(ContactIdentityResolver.fingerprintHex(it).lowercase())
                    }
                    if (ContactIdentityResolver.isNoiseKeyHex(peerID)) {
                        ContactIdentityResolver.bytesFromHex(peerID)?.let {
                            add(ContactIdentityResolver.fingerprintHex(it).lowercase())
                        }
                    }
                }
                if (candidateFingerprints.any { candidate ->
                        blockedFingerprints.any { it.equals(candidate, ignoreCase = true) }
                    }
                ) {
                    return true
                }
            }

            if (blockedNostrPubkeys.isNotEmpty()) {
                val resolution = runCatching { ContactDirectory.resolve(peerID) }.getOrNull()
                val candidatePubkeys = buildSet {
                    ContactIdentityResolver.nostrPubkeyHex(peerID)?.let { add(it.lowercase()) }
                    AccountNostrConversations.pubkeyHex(peerID)?.let { add(it.lowercase()) }
                    resolution?.nostrPubkey?.let(ContactIdentityResolver::nostrPubkeyHex)
                        ?.let { add(it.lowercase()) }
                    GeohashAliasRegistry.get(peerID)?.let(ContactIdentityResolver::nostrPubkeyHex)
                        ?.let { add(it.lowercase()) }
                }
                if (candidatePubkeys.any { candidate ->
                        blockedNostrPubkeys.any { it.equals(candidate, ignoreCase = true) }
                    }
                ) {
                    return true
                }
            }
            false
        }.getOrDefault(false)
    }
}
