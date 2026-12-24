package com.bitchat.android.chat.session

import android.app.Application
import android.util.Log
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.uniquePeerIDForNickname
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.routing.MessageRouter
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/**
 * Manages favorite relationships, reciprocal favorite state, and peer nickname lookup.
 */
@ActivityRetainedScoped
class ContactFavorites @Inject constructor(
    private val application: Application,
    private val state: ChatState,
    private val dataManager: DataManager,
    private val privateChatManager: PrivateChatManager,
    private val identityManager: SecureIdentityStateManager,
    private val meshAccess: MeshAccess
) {
    companion object {
        private const val TAG = "ContactFavorites"
    }

    fun getPeerIDForNickname(nickname: String): String? {
        return uniquePeerIDForNickname(nickname, meshAccess.unified.getPeerNicknames())
    }

    fun nicknameForPeer(peerID: String): String? {
        val contact = ContactDirectory.resolve(peerID)
        val meshPeerID = contact.meshPeerID ?: peerID
        return contact.displayName
            ?: state.peerNicknames.value[meshPeerID]
            ?: try {
                meshAccess.unified.getPeerNicknames()[meshPeerID]
            } catch (_: Exception) {
                null
            }
    }

    fun toggleFavorite(peerID: String) {
        Log.d(TAG, "toggleFavorite called for peerID: $peerID")
        privateChatManager.toggleFavorite(peerID)

        try {
            val mesh = meshAccess.unified
            var noiseKey: ByteArray? = null
            var nickname: String = mesh.getPeerNicknames()[peerID] ?: peerID

            val peerInfo = mesh.getPeerInfo(peerID)
            if (peerInfo?.noisePublicKey != null) {
                noiseKey = peerInfo.noisePublicKey
                nickname = peerInfo.nickname
            } else if (ContactIdentityResolver.isNoiseKeyHex(peerID)) {
                noiseKey = ContactIdentityResolver.bytesFromHex(peerID)
                val rel = noiseKey?.let {
                    FavoritesPersistenceService.shared.getFavoriteStatus(it)
                }
                if (rel != null) nickname = rel.peerNickname
            } else {
                val contact = ContactDirectory.resolve(peerID)
                noiseKey = contact.noisePublicKey
                contact.displayName?.let { nickname = it }
            }

            if (noiseKey != null) {
                val fingerprint = identityManager.generateFingerprint(noiseKey)
                val isNowFavorite = dataManager.favoritePeers.contains(fingerprint)

                FavoritesPersistenceService.shared.updateFavoriteStatus(
                    noisePublicKey = noiseKey,
                    nickname = nickname,
                    isFavorite = isNowFavorite
                )

                runCatching {
                    MessageRouter
                        .getInstance(application, mesh)
                        .sendFavoriteNotification(peerID, isNowFavorite)
                }
            }
        } catch (_: Exception) { }

        logCurrentFavoriteState()
    }

    fun refreshPeerFavoritedUs() {
        try {
            val fingerprints = FavoritesPersistenceService.shared
                .getAllRelationships()
                .filter { it.theyFavoritedUs }
                .mapNotNull { relationship ->
                    runCatching {
                        ContactIdentityResolver.fingerprintHex(relationship.peerNoisePublicKey)
                    }.getOrNull()
                }
                .toSet()
            state.setPeerFavoritedUs(fingerprints)
        } catch (_: Exception) { }
    }

    fun logCurrentFavoriteState() {
        Log.i(TAG, "=== CURRENT FAVORITE STATE ===")
        Log.i(TAG, "StateFlow favorite peers: ${state.favoritePeers.value}")
        Log.i(TAG, "DataManager favorite peers: ${dataManager.favoritePeers}")
        Log.i(TAG, "Peer fingerprints: ${privateChatManager.getAllPeerFingerprints()}")
        Log.i(TAG, "==============================")
    }
}
