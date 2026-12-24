package com.bitchat.android.mesh.incoming

import com.bitchat.android.favorites.FavoriteControlMessage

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
                val changed = com.bitchat.android.favorites.FavoritesPersistenceService.shared.updatePeerFavoritedUs(noiseKey, control.isFavorite)
                val npub = control.npub
                if (npub != null) {
                    com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateNostrPublicKey(noiseKey, npub)
                    com.bitchat.android.favorites.FavoritesPersistenceService.shared.updateNostrPublicKeyForPeerID(fromPeerID, npub)
                }
                // A repeated control (e.g. re-sent on reconnect) changes nothing worth announcing.
                if (!changed) return

                val rel = com.bitchat.android.favorites.FavoritesPersistenceService.shared.getFavoriteStatus(noiseKey)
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
