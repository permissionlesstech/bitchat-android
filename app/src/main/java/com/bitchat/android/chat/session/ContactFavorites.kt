package com.bitchat.android.chat.session

import android.app.Application
import android.util.Log
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.uniquePeerIDForNickname
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.invite.FriendInvite
import com.bitchat.android.invite.FriendInviteAcceptResult
import com.bitchat.android.invite.FriendInviteError
import com.bitchat.android.invite.FriendInviteSupport
import com.bitchat.android.invite.GroupInvite
import com.bitchat.android.invite.InviteLink
import com.bitchat.android.nostr.dm.NostrPeerInteropStore
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.FavoritesAccess
import com.bitchat.android.services.routing.MessageRouterAccess
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    private val meshAccess: MeshAccess,
    private val routerAccess: MessageRouterAccess,
    private val favoritesAccess: FavoritesAccess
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
                    favoritesAccess.current.getFavoriteStatus(it)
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

                favoritesAccess.current.updateFavoriteStatus(
                    noisePublicKey = noiseKey,
                    nickname = nickname,
                    isFavorite = isNowFavorite
                )

                runCatching {
                    routerAccess.bind(mesh).sendFavoriteNotification(peerID, isNowFavorite)
                }
            }
        } catch (_: Exception) { }

        logCurrentFavoriteState()
    }

    /** Null while our keys are not ready. */
    suspend fun buildMyFriendInvite(
        nostrIdentityProvider: () -> NostrIdentity? = {
            runCatching { NostrIdentityBridge.getCurrentNostrIdentity(application) }.getOrNull()
        }
    ): FriendInvite? = withContext(Dispatchers.IO) {
        val mesh = meshAccess.unified
        val noiseKey = mesh.getStaticNoisePublicKey()?.takeIf { it.size == 32 } ?: return@withContext null
        val signingKey = mesh.getSigningPublicKey()?.takeIf { it.size == 32 } ?: return@withContext null
        val nostrIdentity = nostrIdentityProvider() ?: return@withContext null
        FriendInvite.makeSigned(
            nickname = state.getNicknameValue(),
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            nostrIdentity = nostrIdentity,
            signWithEd25519 = { digest -> mesh.signData(digest) }
        )
    }

    /** Null while our keys are not ready. */
    suspend fun buildGroupInvite(group: BitchatGroup): GroupInvite? = withContext(Dispatchers.IO) {
        val mesh = meshAccess.unified
        val nostrIdentity = runCatching {
            NostrIdentityBridge.getCurrentNostrIdentity(application)
        }.getOrNull() ?: return@withContext null
        GroupInvite.makeSigned(
            group = group,
            nickname = state.getNicknameValue(),
            noisePublicKey = mesh.getStaticNoisePublicKey() ?: return@withContext null,
            signingPublicKey = mesh.getSigningPublicKey() ?: return@withContext null,
            nostrIdentity = nostrIdentity,
            signWithEd25519 = mesh::signData
        )
    }

    /**
     * Accepts the invite in [rawText]. A friend's makes both of us favorites. A group's makes the
     * inviter our favorite and tells them who we are, so that they can add us.
     */
    suspend fun acceptInvite(
        rawText: String,
        favorites: FavoritesPersistenceService = favoritesAccess.current,
        peerInteropStore: NostrPeerInteropStore = NostrPeerInteropStore.shared,
        nostrIdentityProvider: () -> NostrIdentity? = {
            runCatching { NostrIdentityBridge.getCurrentNostrIdentity(application) }.getOrNull()
        },
        isKnownGroupMember: (String) -> Boolean = { fp ->
            FriendInviteSupport.isGroupMemberKnown(application, fp)
        },
        isInGroup: (conversationID: String) -> Boolean = { id ->
            GroupRuntime.getInstance(application).groups.value.any { it.peerID == id }
        },
        dispatchFavoriteNotification: (
            toPeerID: String,
            recipientNpubHint: String,
            customFavoritePayload: String?
        ) -> Unit = { toPeerID, recipientNpubHint, customFavoritePayload ->
            runCatching {
                routerAccess.bind(meshAccess.unified)
                    .sendFavoriteNotification(
                        toPeerID = toPeerID,
                        isFavorite = true,
                        recipientNpubHint = recipientNpubHint,
                        customFavoritePayload = customFavoritePayload
                    )
            }
        }
    ): FriendInviteAcceptResult {
        val invite = withContext(Dispatchers.Default) { InviteLink.parse(rawText) }
            ?: return FriendInviteAcceptResult.Failed(FriendInviteError.INVALID_LINK)

        val mesh = meshAccess.unified
        val myNoiseKey = mesh.getStaticNoisePublicKey()?.takeIf { it.size == 32 }
            ?: return FriendInviteAcceptResult.Failed(FriendInviteError.MISSING_OWN_IDENTITY)
        if (myNoiseKey.contentEquals(invite.noisePublicKey)) {
            return FriendInviteAcceptResult.Failed(FriendInviteError.CANNOT_INVITE_SELF)
        }

        val fingerprint = invite.noiseFingerprint
        val nostrHex = invite.nostrPubkeyHex
        if (dataManager.isUserBlocked(fingerprint) ||
            (nostrHex != null && dataManager.isGeohashUserBlocked(nostrHex.lowercase()))
        ) {
            return FriendInviteAcceptResult.Failed(FriendInviteError.BLOCKED_CONTACT)
        }

        if (invite is GroupInvite && isInGroup(invite.groupConversationID)) {
            return FriendInviteAcceptResult.Failed(FriendInviteError.ALREADY_IN_GROUP)
        }

        val isStored = withContext(Dispatchers.IO) {
            val canBind = FriendInviteSupport.canBindNostrIdentityFromUnauthenticatedChannel(
                noiseKey = invite.noisePublicKey,
                signingKey = invite.signingPublicKey,
                nostrNpub = invite.nostrNpub,
                hasVerifiedEd25519Binding = invite.hasVerifiedEd25519Binding,
                favorites = favorites,
                identityManager = identityManager,
                meshService = mesh,
                isAcceptedByUser = true,
                isKnownGroupMember = isKnownGroupMember
            )
            if (!canBind) return@withContext false
            FriendInviteSupport.cacheVerifiedInviteIdentity(
                invite = invite,
                identityManager = identityManager,
                peerInteropStore = peerInteropStore
            )
            favorites.establishFavorite(
                peerNoisePublicKey = invite.noisePublicKey,
                peerNostrPublicKey = invite.nostrNpub,
                peerNickname = invite.nickname,
                peerSigningPublicKey = invite.signingPublicKey.takeIf { invite.hasVerifiedEd25519Binding },
                // Whoever sent a group's link has yet to decide about us.
                isMutual = invite is FriendInvite
            )
            true
        }
        if (!isStored) return FriendInviteAcceptResult.Failed(FriendInviteError.KNOWN_WITH_OTHER_KEYS)
        dataManager.addFavorite(fingerprint)
        state.setFavoritePeers(dataManager.favoritePeers.toSet())
        refreshPeerFavoritedUs(favorites)

        val acceptancePayload = buildMyFriendInvite(nostrIdentityProvider)
            ?.favoriteAcceptancePayload(
                includeEd25519Binding = invite.hasVerifiedEd25519Binding
            )
        dispatchFavoriteNotification(
            invite.contactConversationID,
            invite.nostrNpub,
            acceptancePayload
        )
        return FriendInviteAcceptResult.Accepted(
            invite = invite,
            conversationID = invite.contactConversationID
        )
    }

    fun refreshPeerFavoritedUs(
        favorites: FavoritesPersistenceService = favoritesAccess.current
    ) {
        try {
            val fingerprints = favorites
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
