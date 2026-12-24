package com.bitchat.android.groups

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.favorites.FavoriteRelationship
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.groups.crew.CrewCheckInPayload
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.mediaFileName
import com.bitchat.android.noise.NoiseSession
import com.bitchat.android.nostr.dm.DmRelayListResolver
import com.bitchat.android.nostr.dm.NostrEmbeddedBitChat
import com.bitchat.android.nostr.dm.NostrPeerInteropStore
import com.bitchat.android.nostr.dm.NostrPeerWireMode
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.DataManager
import com.bitchat.android.service.notifications.NotificationManager
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Connects the group logic to this app. [post] runs an action on the thread that owns the group
 * state, where every method here is called too.
 */
internal class AndroidGroupEnvironment(
    private val context: Context,
    private val post: (() -> Unit) -> Unit,
    private val canSendCrewLocation: (String) -> Boolean = { true },
    private val isGroupActive: (String) -> Boolean = { true }
) : GroupEnvironment {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val relays by lazy { NostrRelayManager.getInstance(context) }
    private val notifications by lazy {
        NotificationManager(context, NotificationManagerCompat.from(context))
    }
    private val preferences by lazy { DataManager(context) }
    private val liveVoice by lazy { LiveVoiceManager.getInstance(context) }
    private var blockListGeneration: Long? = null
    private var identities: SecureIdentityStateManager? = null
    private val fingerprints = ConcurrentHashMap<String, String>()

    private val mesh: MeshService
        get() = MeshServiceHolder.unifiedMeshService
            ?: MeshServiceHolder.getUnifiedOrCreate(context)

    override val nowMs: Long get() = System.currentTimeMillis()

    override val nickname: String
        get() = AppStateStore.nickname.value.ifBlank { preferences.loadNickname() }

    override val myPeerID: String get() = mesh.myPeerID

    override fun myFingerprint(): String? =
        mesh.getIdentityFingerprint().lowercase().takeIf(BitchatGroup.FINGERPRINT::matches)

    override fun mySigningKey(): ByteArray? = mesh.getSigningPublicKey()?.takeIf { it.size == 32 }

    override fun sign(data: ByteArray): ByteArray? = mesh.signData(data)

    override fun myNostrIdentity(): NostrIdentity? =
        NostrIdentityBridge.getCurrentNostrIdentity(context)

    /** Drops everything that belongs to the identity a panic wipe is about to erase. */
    fun forget() {
        identities = null
        blockListGeneration = null
        fingerprints.clear()
        notifications.clearAllNotifications(removeConversationShortcuts = true)
    }

    // People

    override fun contacts(): List<GroupContact> {
        val ownFingerprint = myFingerprint()
        val contacts = LinkedHashMap<String, GroupContact>()
        val transport = mesh
        transport.getPeerNicknames().forEach { (peerID, nickname) ->
            val fingerprint = fingerprintOf(peerID) ?: return@forEach
            val peer = transport.getPeerInfo(peerID) ?: return@forEach
            val proven = identities().getAuthenticatedPeerState(fingerprint)
            contacts[fingerprint] = GroupContact(
                fingerprint,
                proven?.signingPublicKey ?: peer.signingPublicKey?.takeIf { it.size == 32 },
                nickname,
                GroupSupport.from(
                    peer.capabilities ?: proven?.capabilities, peer.hasVerifiedAnnouncement
                ),
                isOnMesh = true,
                nostrPubkeyHex = favoriteNostrPubkeyHex(fingerprint)
            )
        }
        favorites().filter { it.isFavorite }.forEach { favorite ->
            val fingerprint = fingerprintOf(favorite)
            val pubkeyHex = nostrPubkeyHex(favorite) ?: return@forEach
            if (fingerprint in contacts) return@forEach
            val proven = identities().getAuthenticatedPeerState(fingerprint)
            contacts[fingerprint] = GroupContact(
                fingerprint,
                proven?.signingPublicKey,
                favorite.peerNickname,
                GroupSupport.from(proven?.capabilities, hasVerifiedAnnouncement = false),
                isOnMesh = false,
                nostrPubkeyHex = pubkeyHex
            )
        }
        return contacts.values.filter { it.fingerprint != ownFingerprint && !isBlocked(it.fingerprint) }
    }

    /** Fingerprint proven by the peer's current Noise session. */
    fun fingerprintOf(peerID: String): String? {
        val transport = mesh
        if (!transport.hasEstablishedSession(peerID)) return null
        return transport.getPeerFingerprint(peerID)?.lowercase()
            ?.takeIf(BitchatGroup.FINGERPRINT::matches)
    }

    override fun connectedPeerID(fingerprint: String): String? {
        val peerID = peerID(fingerprint)
        return peerID.takeIf { isInRange(it) && fingerprintOf(it) == fingerprint }
    }

    override fun requestSession(fingerprint: String) = requestSessionWithPeer(peerID(fingerprint))

    fun requestSessionsWithNearbyPeers() {
        mesh.getPeerNicknames().keys.filter { it != myPeerID }.forEach(::requestSessionWithPeer)
    }

    private fun requestSessionWithPeer(peerID: String) {
        val transport = mesh
        if (!isInRange(peerID) || transport.hasEstablishedSession(peerID)) return
        if (transport.getSessionState(peerID) is NoiseSession.NoiseSessionState.Handshaking) return
        transport.initiateNoiseHandshake(peerID)
    }

    private fun isInRange(peerID: String): Boolean = mesh.getPeerInfo(peerID)?.isConnected == true

    /** Mesh peer IDs are the first 16 characters of the fingerprint. */
    private fun peerID(fingerprint: String): String = fingerprint.take(16)

    /** Asked for every live voice frame too, on the mesh's threads. */
    @Synchronized
    override fun isBlocked(fingerprint: String): Boolean {
        val generation = DataManager.blockListGeneration()
        if (blockListGeneration != generation) {
            preferences.loadBlockedUsers()
            blockListGeneration = generation
        }
        return preferences.isUserBlocked(fingerprint)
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

    private fun identities(): SecureIdentityStateManager =
        identities ?: SecureIdentityStateManager(context).also { identities = it }

    // Transports

    override fun sendState(payload: ByteArray, kind: PendingState, peerID: String) = when (kind) {
        PendingState.INVITE -> mesh.sendGroupInvite(payload, peerID)
        PendingState.KEY_UPDATE -> mesh.sendGroupKeyUpdate(payload, peerID)
    }

    /** Requires a peer ID from [connectedPeerID]. */
    fun sendVoiceFrame(peerID: String, packet: ByteArray) = mesh.sendVoiceFrame(peerID, packet)

    override fun broadcastMessage(payload: ByteArray, recordForGossip: Boolean) =
        mesh.broadcastGroupMessage(payload, recordForGossip)

    override val isNostrConnected: Boolean get() = relays.isDirectMessageRelayConnected

    override fun sendStateViaNostr(
        payload: ByteArray,
        kind: PendingState,
        pubkeyHex: String,
        conversationID: String?,
        onResult: (Boolean) -> Unit
    ) {
        val type = when (kind) {
            PendingState.INVITE -> NoisePayloadType.GROUP_INVITE
            PendingState.KEY_UPDATE -> NoisePayloadType.GROUP_KEY_UPDATE
        }
        publish(
            content = NostrEmbeddedBitChat.encodeGroupStateForNostr(type, payload, pubkeyHex, myPeerID),
            pubkeyHex = pubkeyHex,
            ephemeral = false,
            owner = conversationID?.let(::groupOwner),
            deliveryGuard = conversationID?.let { id -> { isGroupActive(id) } },
            onResult = onResult
        )
    }

    override fun sendMessageViaNostr(
        payload: ByteArray,
        pubkeyHex: String,
        conversationID: String?,
        onResult: (Boolean) -> Unit
    ) = publish(
        content = NostrEmbeddedBitChat.encodeGroupMessageForNostr(payload, pubkeyHex, myPeerID),
        pubkeyHex = pubkeyHex,
        ephemeral = false,
        owner = conversationID?.let(::groupOwner),
        deliveryGuard = conversationID?.let { id -> { isGroupActive(id) } },
        onResult = onResult
    )

    override fun sendEphemeralMessageViaNostr(
        conversationID: String,
        payload: ByteArray,
        pubkeyHex: String,
        onResult: (Boolean) -> Unit
    ) = publish(
        content = NostrEmbeddedBitChat.encodeGroupMessageForNostr(payload, pubkeyHex, myPeerID),
        pubkeyHex = pubkeyHex,
        ephemeral = true,
        owner = null,
        deliveryGuard = { canSendCrewLocation(conversationID) },
        onResult = onResult
    )

    override fun cancelPendingNostr(conversationID: String) {
        relays.cancelPendingEvents(groupOwner(conversationID))
    }

    private fun groupOwner(conversationID: String): String = "group:$conversationID"

    private fun publish(
        content: String?,
        pubkeyHex: String,
        ephemeral: Boolean,
        owner: String?,
        deliveryGuard: (() -> Boolean)?,
        onResult: (Boolean) -> Unit
    ) {
        if (deliveryGuard?.invoke() == false) return post { onResult(false) }
        val identity = myNostrIdentity()
        if (content == null || identity == null) return post { onResult(false) }
        background.launch {
            if (deliveryGuard?.invoke() == false) {
                post { onResult(false) }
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
            if (event == null || deliveryGuard?.invoke() == false) {
                post { onResult(false) }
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
                    post { onResult(accepted) }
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
                                if (deliveryGuard?.invoke() == false) return@deliverToMissedInboxRelays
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

    override fun appendMessage(conversationID: String, message: BitchatMessage): Boolean =
        AppStateStore.addPrivateMessage(conversationID, message)

    override fun absorbLiveVoice(conversationID: String, message: BitchatMessage): Boolean =
        liveVoice.absorbFinalizedGroupNote(conversationID, message)

    override fun absorbLiveVoice(
        conversationID: String,
        message: BitchatMessage,
        onIncompleteRecovery: ((BitchatMessage) -> Unit)?
    ): Boolean = liveVoice.absorbFinalizedGroupNote(conversationID, message, onIncompleteRecovery)

    override fun onInternetWalkieVoice(
        conversationID: String,
        groupName: String,
        message: BitchatMessage,
        walkiePtt: WalkiePttPayload?,
        viaNostr: Boolean,
        isUnsolicitedGroup: Boolean,
        senderFingerprint: String?
    ) {
        if (!isGroupActive(conversationID) || (senderFingerprint != null && isBlocked(senderFingerprint))) return
        val burstID = walkiePtt?.burstIDHex
            ?: LiveVoiceManager.burstIDFromVoiceFileName(message.mediaFileName)
            ?: return
        val senderPeerID = message.senderPeerID ?: return
        if (!liveVoice.claimInternetGroupBurst(senderPeerID, conversationID, burstID)) return
        val allowGroupMemberWithoutFavorite = allowWalkieDownloadWithoutFavorite(
            isUnsolicitedGroup = isUnsolicitedGroup,
            isWalkieTunedToGroup = liveVoice.isWalkieTunedToGroup(conversationID)
        )
        runCatching {
            RemoteMediaService.getInstance(context).loadForWalkie(
                message = message,
                allowGroupMemberWithoutFavorite = allowGroupMemberWithoutFavorite
            ) { file ->
                if (
                    file == null ||
                    !isGroupActive(conversationID) ||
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

    override fun conversation(conversationID: String): List<BitchatMessage> =
        AppStateStore.privateMessages.value[conversationID].orEmpty()

    override fun setDeliveryStatus(messageID: String, status: DeliveryStatus) =
        AppStateStore.updatePrivateMessageStatus(messageID, status)

    override fun deleteConversation(conversationID: String) {
        liveVoice.discardGroup(conversationID)
        AppStateStore.deletePrivateConversation(conversationID)
        ConversationListPreferences.getInstance(context).removeConversation(conversationID)
        NotificationManager.acknowledgeConversation(context, conversationID)
        notifications.removeConversationShortcut(conversationID)
    }

    override fun addSystemMessage(text: String) = AppStateStore.addPublicMessage(
        BitchatMessage.appNotice(text)
    )

    override fun isViewing(conversationID: String): Boolean =
        isInForeground() && AppStateStore.selectedPrivateChatPeer.value == conversationID

    override fun notify(conversationID: String, title: String, text: String) {
        syncNotificationContext()
        notifications.showPrivateMessageNotification(conversationID, title, text)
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

    private fun isInForeground(): Boolean =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    override fun text(id: Int, vararg arguments: Any): String = context.getString(id, *arguments)

    override fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable {
        val job = background.launch {
            delay(delayMs)
            post(action)
        }
        return GroupEnvironment.Cancellable(job::cancel)
    }

    internal companion object {
        fun allowWalkieDownloadWithoutFavorite(
            isUnsolicitedGroup: Boolean,
            isWalkieTunedToGroup: Boolean
        ): Boolean = !isUnsolicitedGroup && isWalkieTunedToGroup
    }
}
