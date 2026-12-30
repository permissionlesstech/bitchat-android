package com.bitchat.android.services.routing

import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.nostr.dm.AccountNostrConversations
import com.bitchat.android.nostr.dm.NostrPeerInteropStore
import com.bitchat.android.nostr.dm.NostrPeerWireMode

/** How a private message reaches a peer over Nostr. */
internal sealed interface NostrRoute {
    data object None : NostrRoute
    data class BitChatAcked(val target: String) : NostrRoute
    data class StandardNip17Plaintext(
        val target: String,
        val accountPubkeyHex: String?,
        val useFavoriteTransport: Boolean
    ) : NostrRoute
    data class AccountBitChat(val accountPubkeyHex: String) : NostrRoute
}

/** Finds out whether, and in which message format, a peer can be reached over Nostr. */
internal object NostrRouteResolver {
    fun resolveNostrRoute(
        rawPeerID: String,
        conversationID: String,
        nostrTarget: String
    ): NostrRoute {
        val hasFavoriteRoute = hasNostrRoute(nostrTarget)
        val accountPubkey = resolveAccountDmPubkey(conversationID, rawPeerID)
        val isPlainNip17 = isStandardNip17PlaintextPeer(rawPeerID, conversationID)
        return when {
            isPlainNip17 && hasFavoriteRoute -> NostrRoute.StandardNip17Plaintext(
                target = nostrTarget,
                accountPubkeyHex = accountPubkey,
                useFavoriteTransport = true
            )
            isPlainNip17 && accountPubkey != null -> NostrRoute.StandardNip17Plaintext(
                target = nostrTarget,
                accountPubkeyHex = accountPubkey,
                useFavoriteTransport = false
            )
            hasFavoriteRoute -> NostrRoute.BitChatAcked(target = nostrTarget)
            accountPubkey != null -> NostrRoute.AccountBitChat(accountPubkeyHex = accountPubkey)
            else -> NostrRoute.None
        }
    }

    fun isStandardNip17PlaintextPeer(peerID: String, conversationID: String): Boolean {
        if (AccountNostrConversations.isStandardNip17Plaintext(peerID, conversationID)) return true
        val favPubkeyHex = resolveFavoriteNostrPubkey(peerID)
            ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?: resolveFavoriteNostrPubkey(conversationID)
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?: return false
        return NostrPeerInteropStore.shared.mode(favPubkeyHex) == NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT
    }

    fun hasNostrRoute(peerID: String): Boolean =
        resolveFavoriteNostrPubkey(peerID) != null

    fun resolveFavoriteNostrPubkey(peerID: String): String? {
        return try {
            val resolution = ContactDirectory.resolve(peerID)
            if (resolution.isMutualFavorite && resolution.nostrPubkey != null) {
                return resolution.nostrPubkey
            }
            val target = resolution.noiseKeyHex ?: peerID
            if (ContactIdentityResolver.isNoiseKeyHex(target)) {
                val noiseKey = ContactIdentityResolver.bytesFromHex(target) ?: return null
                val fav = FavoritesPersistenceService.shared.getFavoriteStatus(noiseKey)
                fav?.takeIf { it.isMutual }?.peerNostrPublicKey
            } else if (ContactIdentityResolver.isMeshPeerId(target)) {
                val fav = FavoritesPersistenceService.shared.getFavoriteStatus(target)
                fav?.takeIf { it.isMutual }?.peerNostrPublicKey
            } else {
                null
            }
        } catch (_: Exception) { null }
    }

    private fun resolveAccountDmPubkey(conversationID: String, rawPeerID: String): String? =
        AccountNostrConversations.pubkeyHex(rawPeerID, conversationID)
}
