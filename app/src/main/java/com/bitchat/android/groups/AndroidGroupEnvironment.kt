package com.bitchat.android.groups

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.favorites.FavoriteRelationship
import com.bitchat.android.favorites.FavoritesChangeListener
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.mediaFileName
import com.bitchat.android.nostr.AccountNostrConversations
import com.bitchat.android.nostr.DmRelayListResolver
import com.bitchat.android.nostr.NostrEmbeddedBitChat
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrIdentityBridge
import com.bitchat.android.nostr.NostrPeerInteropStore
import com.bitchat.android.nostr.NostrPeerWireMode
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.DataManager
import com.bitchat.android.service.notifications.NotificationFocusState
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.service.notifications.NotificationTextUtils
import com.bitchat.android.service.notifications.messagePreviewLabels
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.launch

/** Connects the group logic to this app. Called on the thread that owns the group state. */
class AndroidGroupEnvironment internal constructor(
    context: Context,
    host: GroupEngineHost
) : MeshGroupEnvironment(context, host) {
    private val relays by lazy { NostrRelayManager.getInstance(context) }
    private val notifications by lazy {
        NotificationManager(context, NotificationManagerCompat.from(context))
    }
    private val preferences by lazy { DataManager(context) }
    private var blockListGeneration: Long? = null
    private var cachedBlockedNostr: Set<String> = emptySet()
    private var blockedFavoriteFingerprints: Set<String> = emptySet()
    private var cachedFavorites: FavoritesPersistenceService? = null
    @Volatile
    private var favoritesDirty = true
    private val favoritesListener = object : FavoritesChangeListener {
        override fun onFavoriteChanged(noiseKeyHex: String) { favoritesDirty = true }
        override fun onAllCleared() { favoritesDirty = true }
    }
    private val fingerprints = ConcurrentHashMap<String, String>()

    override val mesh: MeshService
        get() = MeshServiceHolder.unifiedMeshService
            ?: MeshServiceHolder.getUnifiedOrCreate(context)

    override val nickname: String
        get() = AppStateStore.nickname.value.ifBlank { preferences.loadNickname() }

    override fun myNostrIdentity(): NostrIdentity? =
        NostrIdentityBridge.getCurrentNostrIdentity(context)

    override fun forget() {
        super.forget()
        synchronized(this) {
            blockListGeneration = null
            cachedBlockedNostr = emptySet()
            blockedFavoriteFingerprints = emptySet()
            favoritesDirty = true
            cachedFavorites?.removeListener(favoritesListener)
            cachedFavorites = null
        }
        fingerprints.clear()
        notifications.clearAllNotifications(removeConversationShortcuts = true)
    }

    // People

    override fun contacts(): List<GroupContact> {
        val ownFingerprint = myFingerprint()
        val contacts = meshContacts()
        favorites().filter { it.isFavorite || it.theyFavoritedUs }.forEach { favorite ->
            val fingerprint = fingerprintOf(favorite)
            val pubkeyHex = nostrPubkeyHex(favorite) ?: return@forEach
            if (fingerprint in contacts) return@forEach
            val proven = identities().getAuthenticatedPeerState(fingerprint)
            val signingKey = proven?.signingPublicKey ?: favorite.peerSigningPublicKey
            contacts[fingerprint] = GroupContact(
                fingerprint,
                signingKey,
                favorite.peerNickname.takeUnless { it.equals("Unknown", ignoreCase = true) }
                    ?: AccountNostrConversations.shortNpub(pubkeyHex)
                    ?: favorite.peerNickname,
                // Every version that signs invites with this key has private groups, also if they had
                // none when we last met.
                if (signingKey != null && signingKey.contentEquals(favorite.peerSigningPublicKey)) GroupSupport.SUPPORTED
                else GroupSupport.from(proven?.capabilities, hasVerifiedAnnouncement = false),
                isOnMesh = false,
                nostrPubkeyHex = pubkeyHex,
                isInviteReply = !favorite.isFavorite
            )
        }
        return contacts.values.filter { it.fingerprint != ownFingerprint && !isBlocked(it.fingerprint) }
    }

    /** Asked for every live voice frame too, on the mesh's threads. */
    override fun isBlocked(fingerprint: String, nostrPubkeyHex: String?): Boolean {
        val blockedNostr: Set<String>
        val blockedFavorites: Set<String>
        synchronized(this) {
            refreshBlockListsLocked()
            if (preferences.isUserBlocked(fingerprint)) return true
            blockedNostr = cachedBlockedNostr
            blockedFavorites = if (blockedNostr.isEmpty()) emptySet() else {
                refreshBlockedFavoritesLocked(blockedNostr)
                blockedFavoriteFingerprints
            }
        }
        if (blockedNostr.isEmpty()) return false
        val normalized = nostrPubkeyHex?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        return (normalized != null && normalized in blockedNostr) || fingerprint in blockedFavorites
    }

    private fun refreshBlockListsLocked() {
        val generation = DataManager.blockListGeneration()
        if (blockListGeneration != generation) {
            preferences.loadBlockedUsers()
            preferences.loadGeohashBlockedUsers()
            cachedBlockedNostr = preferences.geohashBlockedUsers
            blockListGeneration = generation
            favoritesDirty = true
        }
    }

    private fun refreshBlockedFavoritesLocked(blockedNostr: Set<String>) {
        val current = runCatching { FavoritesPersistenceService.shared }.getOrNull()
        if (current !== cachedFavorites) {
            cachedFavorites?.removeListener(favoritesListener)
            current?.addListener(favoritesListener)
            cachedFavorites = current
            favoritesDirty = true
        }
        if (!favoritesDirty) return
        favoritesDirty = false
        blockedFavoriteFingerprints = current?.getAllRelationships().orEmpty().mapNotNullTo(HashSet()) { fav ->
            fingerprintOf(fav).takeIf { nostrPubkeyHex(fav)?.let { key -> key in blockedNostr } == true }
        }
    }

    override fun favoriteNostrPubkeyHex(fingerprint: String): String? =
        favorites().firstOrNull { fingerprintOf(it) == fingerprint }?.let(::nostrPubkeyHex)

    private fun favorites(): List<FavoriteRelationship> =
        runCatching { FavoritesPersistenceService.shared.getAllRelationships() }
            .getOrDefault(emptyList())

    private fun fingerprintOf(favorite: FavoriteRelationship): String =
        fingerprints.getOrPut(ContactIdentityResolver.noiseKeyHex(favorite.peerNoisePublicKey)) {
            ContactIdentityResolver.fingerprintHex(favorite.peerNoisePublicKey)
        }

    private fun nostrPubkeyHex(favorite: FavoriteRelationship): String? =
        favorite.peerNostrPublicKey
            ?.let(ContactIdentityResolver::nostrPubkeyHex)
            ?.lowercase()
            ?.takeIf { fixedHex(it) != null }

    // Transports

    override val isNostrConnected: Boolean get() = relays.isDirectMessageRelayConnected

    override fun sendStateViaNostr(
        payload: ByteArray,
        kind: PendingState,
        pubkeyHex: String,
        conversationID: String?,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    ) {
        val type = when (kind) {
            PendingState.INVITE -> NoisePayloadType.GROUP_INVITE
            PendingState.KEY_UPDATE -> NoisePayloadType.GROUP_KEY_UPDATE
        }
        publish(
            content = NostrEmbeddedBitChat.encodeGroupStateForNostr(type, payload, pubkeyHex, myPeerID),
            pubkeyHex = pubkeyHex,
            recipientFingerprint = recipientFingerprint,
            ephemeral = false,
            owner = conversationID?.let(::groupOwner),
            isAllowed = { conversationID == null || host.isGroupActive(conversationID) },
            onResult = onResult
        )
    }

    override fun sendMessageViaNostr(
        payload: ByteArray,
        pubkeyHex: String,
        conversationID: String?,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    ) = publish(
        content = NostrEmbeddedBitChat.encodeGroupMessageForNostr(payload, pubkeyHex, myPeerID),
        pubkeyHex = pubkeyHex,
        recipientFingerprint = recipientFingerprint,
        ephemeral = false,
        owner = conversationID?.let(::groupOwner),
        isAllowed = { conversationID == null || host.isGroupActive(conversationID) },
        onResult = onResult
    )

    override fun sendEphemeralMessageViaNostr(
        conversationID: String,
        payload: ByteArray,
        pubkeyHex: String,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    ) = publish(
        content = NostrEmbeddedBitChat.encodeGroupMessageForNostr(payload, pubkeyHex, myPeerID),
        pubkeyHex = pubkeyHex,
        recipientFingerprint = recipientFingerprint,
        ephemeral = true,
        owner = null,
        isAllowed = { host.canSendCrewLocation(conversationID) },
        onResult = onResult
    )

    override fun cancelPendingNostr(conversationID: String) {
        relays.cancelPendingEvents(groupOwner(conversationID))
    }

    private fun groupOwner(conversationID: String): String = "group:$conversationID"

    private fun publish(
        content: String?,
        pubkeyHex: String,
        recipientFingerprint: String,
        ephemeral: Boolean,
        owner: String?,
        isAllowed: () -> Boolean,
        onResult: (Boolean) -> Unit
    ) {
        val deliveryGuard = { isAllowed() && isNostrRecipientAllowed(recipientFingerprint, pubkeyHex) }
        if (!deliveryGuard()) return host.post { onResult(false) }
        val identity = myNostrIdentity()
        if (content == null || identity == null) return host.post { onResult(false) }
        background.launch {
            if (!deliveryGuard()) {
                host.post { onResult(false) }
                return@launch
            }
            val format = if (NostrPeerInteropStore.shared.mode(pubkeyHex) == NostrPeerWireMode.BITCHAT_NIP44_V2) {
                NostrProtocol.EnvelopeFormat.NIP44_V2
            } else {
                NostrProtocol.EnvelopeFormat.LEGACY_V2
            }
            val event = runCatching {
                NostrProtocol.createBitchatPrivateMessage(
                    content = content,
                    recipientPubkey = pubkeyHex,
                    senderIdentity = identity,
                    preferredFormat = format
                ).single()
            }.getOrNull()
            if (event == null || !deliveryGuard()) {
                host.post { onResult(false) }
            } else {
                NostrRelayManager.registerPendingGiftWrap(event.id)
                val extraRelays = NostrPeerInteropStore.shared.dmRelays(pubkeyHex)
                val ttlMs = if (ephemeral) null else GroupOutbox.MAX_AGE_MS
                relays.sendEventConfirmed(
                    event = event,
                    extraRelayUrls = extraRelays,
                    queueConnectingInboxes = !ephemeral,
                    deliveryGuard = deliveryGuard,
                    owner = owner,
                    ttlMs = ttlMs
                ) { accepted ->
                    host.post { onResult(accepted) }
                }
                // For non-ephemeral messages, refresh the NIP-44 v2 member's inbox list and
                // follow up to any newly advertised inbox relays. For ephemeral location pins,
                // only warm the resolver cache for future pins without queuing this stale pin.
                if (format == NostrProtocol.EnvelopeFormat.NIP44_V2) {
                    runCatching {
                        val resolver = DmRelayListResolver.getInstance(context)
                        if (ephemeral) {
                            resolver.resolveIfStale(pubkeyHex)
                        } else {
                            resolver.deliverToMissedInboxRelays(pubkeyHex, extraRelays) { missedRelays ->
                                if (!deliveryGuard()) return@deliverToMissedInboxRelays
                                relays.sendEventToInboxRelays(
                                    event = event,
                                    inboxRelayUrls = missedRelays,
                                    deliveryGuard = deliveryGuard,
                                    owner = owner,
                                    ttlMs = ttlMs
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Conversations

    override fun onInternetWalkieVoice(
        conversationID: String,
        groupName: String,
        message: BitchatMessage,
        walkiePtt: WalkiePttPayload?,
        viaNostr: Boolean,
        isUnsolicitedGroup: Boolean,
        senderFingerprint: String?
    ) {
        if (!host.isGroupActive(conversationID) || (senderFingerprint != null && isBlocked(senderFingerprint))) return
        val burstID = walkiePtt?.burstIDHex
            ?: LiveVoiceManager.burstIDFromVoiceFileName(message.mediaFileName)
            ?: return
        val senderPeerID = message.senderPeerID ?: return
        if (!liveVoice.claimInternetGroupBurst(senderPeerID, conversationID, burstID)) return
        val allowGroupMemberWithoutFavorite = GroupVoice.allowsDownloadWithoutFavorite(
            isUnsolicitedGroup = isUnsolicitedGroup,
            isWalkieTunedToGroup = liveVoice.isWalkieTunedToGroup(conversationID)
        )
        runCatching {
            RemoteMediaService.getInstance(context).loadForWalkie(
                message = message,
                conversationID = conversationID,
                allowGroupMemberWithoutFavorite = allowGroupMemberWithoutFavorite
            ) { file ->
                if (
                    file == null ||
                    !host.isGroupActive(conversationID) ||
                    (senderFingerprint != null && isBlocked(senderFingerprint))
                ) {
                    liveVoice.releaseInternetGroupBurst(senderPeerID, conversationID, burstID)
                } else {
                    val started = runCatching {
                        liveVoice.playInternetGroupBurst(
                            peerID = senderPeerID,
                            nickname = message.sender,
                            conversationID = conversationID,
                            burstID = burstID,
                            file = file,
                            requireClaim = true
                        )
                    }.getOrDefault(false)
                    if (!started) {
                        liveVoice.releaseInternetGroupBurst(senderPeerID, conversationID, burstID)
                    }
                }
            }
        }.onFailure {
            liveVoice.releaseInternetGroupBurst(senderPeerID, conversationID, burstID)
        }
    }

    override fun deleteConversation(conversationID: String) {
        liveVoice.discardGroup(conversationID)
        AppStateStore.deletePrivateConversation(conversationID)
        ConversationListPreferences.getInstance(context).removeConversation(conversationID)
        NotificationManager.acknowledgeConversation(context, conversationID)
        notifications.removeConversationShortcut(conversationID)
    }

    override fun isViewing(conversationID: String): Boolean =
        !NotificationFocusState.isAppInBackground() &&
            AppStateStore.isViewingPrivateConversation(conversationID)

    override fun notify(conversationID: String, title: String, text: String) {
        syncNotificationContext()
        notifications.showPrivateMessageNotification(conversationID, title, text)
    }

    override fun notifyGroupMessage(
        conversationID: String,
        groupName: String,
        senderNickname: String,
        text: String
    ) {
        syncNotificationContext()
        notifications.showGroupMessageNotification(conversationID, groupName, senderNickname, text)
    }

    override fun notifyGroupInvite(conversationID: String, groupName: String, notice: String) {
        syncNotificationContext()
        notifications.showGroupInviteNotification(conversationID, groupName, notice)
    }

    override fun notifyGroupRemoved(conversationID: String, groupName: String) {
        syncNotificationContext()
        notifications.showGroupRemovedNotification(conversationID, groupName)
    }

    override fun notifyGroupAdminChanged(
        conversationID: String,
        groupName: String,
        isNowAdmin: Boolean
    ) {
        syncNotificationContext()
        notifications.showGroupAdminChangedNotification(conversationID, groupName, isNowAdmin)
    }

    override fun notifyCrewCheckIn(
        conversationID: String,
        groupName: String,
        senderNickname: String,
        senderFingerprint: String,
        checkIn: CrewCheckInPayload,
        hasLocation: Boolean
    ) {
        syncNotificationContext()
        notifications.showCrewCheckInNotification(
            groupPeerID = conversationID,
            groupName = groupName,
            senderNickname = senderNickname,
            senderFingerprint = senderFingerprint,
            checkIn = checkIn,
            hasLocation = hasLocation
        )
    }

    private fun syncNotificationContext() {
        notifications.syncFocusFromApp()
    }

    override fun text(id: GroupText, vararg arguments: Any): String =
        context.getString(id.stringRes, *arguments)

    override val previewLabels: NotificationTextUtils.Labels get() = context.messagePreviewLabels()
}
