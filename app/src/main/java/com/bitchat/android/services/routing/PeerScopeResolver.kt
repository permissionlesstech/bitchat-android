package com.bitchat.android.services.routing

import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.nostr.dm.AccountNostrConversations

/**
 * Finds every ID a peer is known by, so that a message queued under one ID can be found under
 * another: conversation, mesh peer, Noise key and Nostr key.
 */
internal class PeerScopeResolver(private val currentMesh: () -> MeshService) {
    fun matchingPeerScopes(peerID: String): Set<String> {
        val scopes = linkedSetOf<String>()
        val trimmed = peerID.trim()
        if (trimmed.isNotEmpty()) scopes.add(trimmed.lowercase())
        runCatching {
            val canonical = ContactDirectory.canonicalConversationId(trimmed)
            if (canonical.isNotEmpty()) scopes.add(canonical.lowercase())
            ContactDirectory.aliasesForConversation(trimmed).forEach {
                if (it.isNotBlank()) scopes.add(it.lowercase())
            }
            ContactDirectory.aliasesForConversation(canonical).forEach {
                if (it.isNotBlank()) scopes.add(it.lowercase())
            }
        }
        runCatching {
            currentMesh().getPeerInfo(trimmed)?.noisePublicKey?.let { key ->
                scopes.add(ContactIdentityResolver.noiseKeyHex(key).lowercase())
                scopes.add(ContactIdentityResolver.contactConversationIdForNoiseKey(key).lowercase())
                scopes.add(ContactIdentityResolver.peerIdForNoiseKey(key).lowercase())
            }
        }
        runCatching {
            GeohashAliasRegistry.get(trimmed)?.takeIf { it.isNotBlank() }?.let {
                scopes.add(it.lowercase())
            }
            AccountNostrConversations.pubkeyHex(trimmed, trimmed)?.takeIf { it.isNotBlank() }?.let {
                scopes.add(it.lowercase())
            }
            NostrRouteResolver.resolveFavoriteNostrPubkey(trimmed)
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
                ?.takeIf { it.isNotBlank() }
                ?.let { scopes.add(it.lowercase()) }
        }
        // Derive deterministic 16-hex mesh peer IDs for offline contact_<fp> and 64-hex noise key
        // scopes so cancellations and deferred tombstones match 16-hex mesh buckets.
        val derived = mutableListOf<String>()
        for (scope in scopes) {
            ContactIdentityResolver.fingerprintFromContactConversationId(scope)?.let { fp ->
                if (fp.length >= 16) derived.add(fp.take(16))
            }
            if (ContactIdentityResolver.isNoiseKeyHex(scope)) {
                ContactIdentityResolver.peerIdForNoiseKeyHex(scope)?.let { derived.add(it.lowercase()) }
            }
        }
        scopes.addAll(derived)
        return scopes
    }

    fun bucketMatchesPeer(bucketKey: String, peerScopes: Set<String>): Boolean {
        val normalized = bucketKey.trim().lowercase()
        if (normalized in peerScopes) return true
        ContactIdentityResolver.fingerprintFromContactConversationId(normalized)?.take(16)?.let {
            if (it in peerScopes) return true
        }
        val canonicalBucket = runCatching {
            ContactDirectory.canonicalConversationId(bucketKey).trim().lowercase()
        }.getOrNull()
        if (canonicalBucket != null) {
            if (canonicalBucket in peerScopes) return true
            ContactIdentityResolver.fingerprintFromContactConversationId(canonicalBucket)?.take(16)?.let {
                if (it in peerScopes) return true
            }
        }
        return false
    }
}
