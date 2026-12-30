package com.bitchat.android.mesh.incoming

import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.ContactIdentityResolver

/** Applies "favorited"/"unfavorited" controls received over the mesh and tells the user about them. */
internal class FavoriteNotificationHandler(
    private val currentDelegate: () -> MessageHandlerDelegate?
) {
    private val delegate: MessageHandlerDelegate? get() = currentDelegate()

    /**
     * Handle favorite/unfavorite notification received over mesh as a private message.
     * Content format: "[FAVORITED]:npub..." or "[UNFAVORITED]:npub..."
     */
    fun handle(content: String, fromPeerID: String) {
        try {
            val control = FavoriteControlMessage.parse(content) ?: return

            val peerInfo = delegate?.getPeerInfo(fromPeerID)
            val noiseKey = peerInfo?.noisePublicKey
            if (noiseKey != null) {
                val favorites = FavoritesPersistenceService.shared
                val validNpub = control.npub?.takeIf { candidateNpub ->
                    val isSigned = FavoriteControlMessage.hasSignedIdentityBundle(content)
                    if (isSigned && !FavoriteControlMessage.verifyAcceptanceBundle(content, noiseKey)) {
                        return@takeIf false
                    }
                    val candidateHex = ContactIdentityResolver.nostrPubkeyHex(candidateNpub)
                        ?: return@takeIf false
                    val existingOwner = favorites.findNoiseKey(candidateNpub)
                    if (existingOwner != null && !existingOwner.contentEquals(noiseKey)) {
                        return@takeIf false
                    }
                    // The session and the signature together prove the pair. What is stored may come
                    // from somebody who claimed this Noise key over Nostr before we met its owner.
                    if (isSigned) return@takeIf true
                    val storedForPeer = favorites.findNostrPubkey(noiseKey)
                        ?.let { ContactIdentityResolver.nostrPubkeyHex(it) }
                    storedForPeer == null || storedForPeer == candidateHex
                }
                // The session proves who favorited us, so that counts even if their npub does not.
                val changed = favorites.updatePeerFavoritedUs(noiseKey, control.isFavorite)
                if (validNpub != null) {
                    favorites.updateNostrPublicKey(noiseKey, validNpub)
                    favorites.updateNostrPublicKeyForPeerID(fromPeerID, validNpub)
                }
                // A repeated control (e.g. re-sent on reconnect) changes nothing worth announcing.
                if (!changed) return

                val rel = favorites.getFavoriteStatus(noiseKey)
                val notice = delegate?.favoriteNotice(control, peerInfo.nickname, weFavoriteThem = rel?.isFavorite == true)
                    ?: return
                val sys = com.bitchat.android.model.BitchatMessage.appNotice(notice)
                delegate?.onMessageReceived(sys)

                // Mirror the notice into the private conversation so it's visible while chatting
                try {
                    val conversationID = com.bitchat.android.conversations.ContactDirectory
                        .canonicalConversationId(fromPeerID)
                    val sysPrivate = com.bitchat.android.model.BitchatMessage.appNotice(
                        content = notice,
                        isPrivate = true,
                        senderPeerID = conversationID
                    )
                    delegate?.onMessageReceived(sysPrivate)
                    if (control.isFavorite) {
                        delegate?.onPeerFavoritedUs(
                            conversationID = conversationID,
                            senderNickname = peerInfo.nickname,
                            isMutual = rel?.isFavorite == true
                        )
                    }
                } catch (_: Exception) {
                    // Best-effort; public notice already delivered
                }
            }
        } catch (_: Exception) {
            // Best-effort; ignore errors
        }
    }
}
