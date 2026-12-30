package com.bitchat.android.nostr.dm

import android.app.Application
import android.util.Log
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.PrivateMessageOrigin
import com.bitchat.android.chat.notice
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ReactionNotificationPolicy
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.invite.FriendInvite
import com.bitchat.android.invite.FriendInviteSupport
import com.bitchat.android.language.AppStrings
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PrivateMessagePacket
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.DataManager
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Handles the payload of a BitChat packet received over Nostr: stores messages, files and favorite
 * changes, acknowledges them, and applies the receipts of others.
 */
internal class NoisePayloadProcessor(
    private val application: Application,
    private val state: ChatState,
    private val dataManager: DataManager,
    private val privateChatManager: PrivateChatManager,
    private val updateDeliveryStatus: (String, DeliveryStatus) -> Unit,
    seenStore: Lazy<SeenMessageStore>,
    private val nostrTransportProvider: () -> NostrTransport,
    private val isAppInBackground: () -> Boolean,
    private val myPeerIDProvider: () -> String,
    private val isRecentForNotification: (Date) -> Boolean,
    private val onNotifyPrivateMessage: (
        conversationID: String,
        senderNickname: String,
        message: BitchatMessage
    ) -> Unit,
    private val onNotifyFavorite: (
        conversationID: String,
        senderNickname: String,
        isMutual: Boolean
    ) -> Unit,
    private val peerInteropStore: NostrPeerInteropStore,
    private val strings: AppStrings
) {
    private companion object {
        const val TAG = "NostrDirectMessageHandler"
    }

    private val seenStore by seenStore

    suspend fun processNoisePayload(
        payload: NoisePayload,
        conversationID: String,
        senderNickname: String,
        timestamp: Date,
        senderPubkey: String,
        recipientIdentity: NostrIdentity,
        isGeohashDm: Boolean
    ) {
        when (payload.type) {
            NoisePayloadType.PRIVATE_MESSAGE -> {
                val pm = PrivateMessagePacket.decode(payload.data) ?: return

                val favoriteControl = FavoriteControlMessage.parse(pm.content)
                if (favoriteControl != null) {
                    val admitted = handleFavoriteControl(
                        control = favoriteControl,
                        rawContent = pm.content,
                        conversationID = conversationID,
                        senderNickname = senderNickname,
                        timestamp = timestamp,
                        senderPubkey = senderPubkey,
                        isGeohashDm = isGeohashDm
                    )
                    if (!admitted) return
                    if (!seenStore.hasDelivered(pm.messageID)) {
                        sendDeliveryAck(pm.messageID, senderPubkey, recipientIdentity, isGeohashDm)
                        seenStore.markDelivered(pm.messageID)
                    }
                    return
                }

                if (pm.content.isBlank()) return

                val existingMessages = state.getPrivateChatsValue()[conversationID] ?: emptyList()
                if (existingMessages.any { it.id == pm.messageID }) {
                    // Duplicate retry after a lost ACK: keep UI/storage idempotent while
                    // re-acknowledging so the sender's persistent outbox can settle.
                    if (!privateChatManager.isPeerBlocked(conversationID)) {
                        sendDeliveryAck(pm.messageID, senderPubkey, recipientIdentity, isGeohashDm)
                        seenStore.markDelivered(pm.messageID)
                    }
                    return
                }

                val type = RemoteMediaReference.messageTypeOf(pm.content)
                val message = BitchatMessage(
                    id = pm.messageID,
                    sender = senderNickname,
                    content = pm.content,
                    type = type,
                    timestamp = timestamp,
                    isRelay = false,
                    isPrivate = true,
                    recipientNickname = state.getNicknameValue(),
                    senderPeerID = conversationID,
                    senderNostrPubkey = senderPubkey,
                    deliveryStatus = DeliveryStatus.Delivered(
                        to = state.getNicknameValue().ifBlank { "Unknown" },
                        at = Date()
                    ),
                    // Kept once the content becomes a local path, so reactions still find it.
                    wireMessageID = pm.messageID.takeIf { type != BitchatMessageType.Message }
                )

                val suppressUnread = seenStore.hasBeenReadLocally(pm.messageID)

                val admitted = withContext(Dispatchers.Main) {
                    privateChatManager.handleIncomingPrivateMessageDurably(
                        message = message,
                        suppressUnread = suppressUnread,
                        origin = PrivateMessageOrigin.NOSTR
                    )
                }
                if (!admitted) {
                    // If the message was already delivered previously (e.g. AppStateStore
                    // deduplicated a retry after UI history was unloaded), still re-ACK unless
                    // the peer is blocked. A genuine persistence failure on a new message has
                    // not been marked delivered yet and must not be acknowledged.
                    if (seenStore.hasDelivered(pm.messageID) && !privateChatManager.isPeerBlocked(conversationID)) {
                        sendDeliveryAck(pm.messageID, senderPubkey, recipientIdentity, isGeohashDm)
                    }
                    return
                }

                // Always emit a delivery ACK once admitted, including when seenStore already
                // recorded an earlier delivery (e.g., retry after history unload and lost ACK).
                sendDeliveryAck(pm.messageID, senderPubkey, recipientIdentity, isGeohashDm)
                seenStore.markDelivered(pm.messageID)

                // Asked only now: the chat may have been left while the message was being written.
                val isViewing = !isAppInBackground() &&
                    AppStateStore.isViewingPrivateConversation(conversationID)
                if (isViewing && !suppressUnread) {
                    sendReadReceipt(pm.messageID, senderPubkey, recipientIdentity, isGeohashDm)
                    seenStore.markReadLocally(pm.messageID)
                    seenStore.markReadReceiptSent(pm.messageID)
                } else if (
                    !suppressUnread &&
                    isRecentForNotification(timestamp) &&
                    ReactionNotificationPolicy.shouldNotify(
                        message,
                        myPeerIDProvider()
                    )
                ) {
                    onNotifyPrivateMessage(conversationID, senderNickname, message)
                }
            }
            NoisePayloadType.DELIVERED -> {
                val messageId = String(payload.data, Charsets.UTF_8)
                runCatching {
                    com.bitchat.android.services.routing.MessageRouter
                        .tryGetInstance()
                        ?.onMessageAcknowledged(messageId, conversationID)
                }
                withContext(Dispatchers.Main) {
                    updateDeliveryStatus(
                        messageId,
                        DeliveryStatus.Delivered(conversationID, Date())
                    )
                }
            }
            NoisePayloadType.READ_RECEIPT -> {
                val messageId = String(payload.data, Charsets.UTF_8)
                runCatching {
                    com.bitchat.android.services.routing.MessageRouter
                        .tryGetInstance()
                        ?.onMessageAcknowledged(messageId, conversationID)
                }
                withContext(Dispatchers.Main) {
                    updateDeliveryStatus(
                        messageId,
                        DeliveryStatus.Read(conversationID, Date())
                    )
                }
            }
            NoisePayloadType.FILE_TRANSFER -> {
                val file = BitchatFilePacket.decode(payload.data)
                if (file != null) {
                    val uniqueMsgId = java.util.UUID.randomUUID().toString().uppercase()
                    val savedPath = FileUtils.saveIncomingFile(application, file)
                    val message = BitchatMessage(
                        id = uniqueMsgId,
                        sender = senderNickname,
                        content = savedPath,
                        type = FileUtils.messageTypeForMime(file.mimeType),
                        timestamp = timestamp,
                        isRelay = false,
                        isPrivate = true,
                        recipientNickname = state.getNicknameValue(),
                        senderPeerID = conversationID,
                        senderNostrPubkey = senderPubkey
                    )
                    Log.d(TAG, "Saved Nostr encrypted incoming file to $savedPath (msgId=$uniqueMsgId)")
                    val admitted = withContext(Dispatchers.Main) {
                        privateChatManager.handleIncomingPrivateMessageDurably(
                            message = message,
                            suppressUnread = false,
                            origin = PrivateMessageOrigin.NOSTR
                        )
                    }
                    if (!admitted) {
                        FileUtils.deleteStoredMediaPaths(
                            application,
                            listOf(savedPath)
                        )
                    } else if (isRecentForNotification(timestamp)) {
                        onNotifyPrivateMessage(conversationID, senderNickname, message)
                    }
                } else {
                    Log.w(TAG, "Failed to decode Nostr file transfer from $conversationID")
                }
            }
            NoisePayloadType.VERIFY_CHALLENGE,
            NoisePayloadType.VERIFY_RESPONSE,
            NoisePayloadType.GROUP_INVITE, // Group states are handled in onGiftWrap.
            NoisePayloadType.GROUP_KEY_UPDATE,
            NoisePayloadType.VOICE_FRAME,
            NoisePayloadType.VIDEO_FRAME,
            NoisePayloadType.PEER_STATE -> Unit
        }
    }

    private fun sendDeliveryAck(
        messageID: String,
        senderPubkey: String,
        recipientIdentity: NostrIdentity,
        isGeohashDm: Boolean
    ) {
        val nostrTransport = nostrTransportProvider()
        if (isGeohashDm) {
            nostrTransport.sendDeliveryAckGeohash(messageID, senderPubkey, recipientIdentity)
        } else {
            nostrTransport.sendDeliveryAckAccount(messageID, senderPubkey, recipientIdentity)
        }
    }

    private fun sendReadReceipt(
        messageID: String,
        senderPubkey: String,
        recipientIdentity: NostrIdentity,
        isGeohashDm: Boolean
    ) {
        val nostrTransport = nostrTransportProvider()
        if (isGeohashDm) {
            nostrTransport.sendReadReceiptGeohash(messageID, senderPubkey, recipientIdentity)
        } else {
            nostrTransport.sendReadReceiptAccount(messageID, senderPubkey, recipientIdentity)
        }
    }

    private suspend fun handleFavoriteControl(
        control: FavoriteControlMessage,
        rawContent: String,
        conversationID: String,
        senderNickname: String,
        timestamp: Date,
        senderPubkey: String,
        isGeohashDm: Boolean
    ): Boolean {
        if (isGeohashDm) return false
        return try {
            val normalizedSenderHex = senderPubkey.trim().lowercase()
            val controlNpub = control.npub
            if (controlNpub != null) {
                val claimedHex = ContactIdentityResolver.nostrPubkeyHex(controlNpub)
                if (claimedHex != normalizedSenderHex) {
                    Log.w(TAG, "Rejecting Nostr favorite control whose npub does not match sender")
                    return false
                }
            }

            val senderNpub = controlNpub ?: ContactIdentityResolver.npubFromHex(normalizedSenderHex)
            var acceptedInvite: FriendInvite? = null
            var noiseKey = senderNpub?.let { FavoritesPersistenceService.shared.findNoiseKey(it) }
                ?: FavoritesPersistenceService.shared.findNoiseKey(normalizedSenderHex)

            if (control.isFavorite) {
                val verifiedInvite = FriendInvite.parseFavoriteAcceptancePayload(
                    content = rawContent.trim(),
                    expectedSenderPubkeyHex = normalizedSenderHex,
                    nickname = senderNickname
                )
                val isAboutSomeoneElse = noiseKey != null &&
                    verifiedInvite?.noisePublicKey?.contentEquals(noiseKey) == false
                if (verifiedInvite != null && !isAboutSomeoneElse) {
                    val identityManager = FavoritesPersistenceService.shared.identityStateManager
                    // Messages can come in before the mesh has started.
                    val myNoiseKey = MeshServiceHolder.unifiedMeshService?.getStaticNoisePublicKey()
                        ?: identityManager.loadStaticKey()?.second
                    val fingerprint = verifiedInvite.noiseFingerprint
                    val isSelf = myNoiseKey == null || myNoiseKey.contentEquals(verifiedInvite.noisePublicKey)
                    val isBlocked = dataManager.isUserBlocked(fingerprint) ||
                        dataManager.isGeohashUserBlocked(normalizedSenderHex)
                    val canBind = !isSelf &&
                        !isBlocked &&
                        FriendInviteSupport.canBindNostrIdentityFromUnauthenticatedChannel(
                            noiseKey = verifiedInvite.noisePublicKey,
                            signingKey = verifiedInvite.signingPublicKey,
                            nostrNpub = verifiedInvite.nostrNpub,
                            hasVerifiedEd25519Binding = verifiedInvite.hasVerifiedEd25519Binding,
                            favorites = FavoritesPersistenceService.shared,
                            identityManager = identityManager,
                            meshService = MeshServiceHolder.unifiedMeshService,
                            isKnownGroupMember = { fp ->
                                FriendInviteSupport.isGroupMemberKnown(application, fp)
                            }
                        )
                    if (!canBind) {
                        Log.w(TAG, "Rejecting Nostr invite acceptance bundle due to policy/conflict")
                        return false
                    }
                    FriendInviteSupport.cacheVerifiedInviteIdentity(
                        invite = verifiedInvite,
                        identityManager = identityManager,
                        peerInteropStore = peerInteropStore
                    )
                    FavoritesPersistenceService.shared.updateNostrPublicKeyForPeerID(
                        verifiedInvite.shortPeerID,
                        verifiedInvite.nostrNpub
                    )
                    noiseKey = verifiedInvite.noisePublicKey
                    acceptedInvite = verifiedInvite
                }
            }

            if (noiseKey == null) {
                Log.w(TAG, "Favorite notification from Nostr sender without known Noise key: ${senderPubkey.take(16)}...")
                return false
            }

            if (dataManager.isUserBlocked(ContactIdentityResolver.fingerprintHex(noiseKey))) return false

            val changed = FavoritesPersistenceService.shared.updatePeerFavoritedUs(noiseKey, control.isFavorite)
            senderNpub?.let { FavoritesPersistenceService.shared.updateNostrPublicKey(noiseKey, it) }
            acceptedInvite?.takeIf { it.hasVerifiedEd25519Binding }?.let {
                FavoritesPersistenceService.shared.updateFromInvite(noiseKey, it.nickname, it.signingPublicKey)
            }
            val peerFavoritedSet = FavoritesPersistenceService.shared
                .getAllRelationships()
                .filter { it.theyFavoritedUs }
                .map { ContactIdentityResolver.fingerprintHex(it.peerNoisePublicKey) }
                .toSet()
            state.setPeerFavoritedUs(peerFavoritedSet)
            if (!changed) return true
            val targetConversationID = ContactIdentityResolver.contactConversationIdForNoiseKey(noiseKey)

            val relationship = FavoritesPersistenceService.shared.getFavoriteStatus(noiseKey)
            val displayName = relationship
                ?.peerNickname
                ?.takeUnless { it.equals("Unknown", ignoreCase = true) }
                ?: senderNickname
            val systemMessage = BitchatMessage.appNotice(
                content = control.notice(
                    displayName,
                    weFavoriteThem = relationship?.isFavorite == true,
                    strings = strings
                ),
                timestamp = timestamp,
                isPrivate = true,
                senderPeerID = targetConversationID
            )

            val admitted = withContext(Dispatchers.Main) {
                privateChatManager.handleIncomingPrivateMessageDurably(
                    message = systemMessage,
                    suppressUnread = true,
                    origin = PrivateMessageOrigin.NOSTR
                )
            }
            if (admitted && control.isFavorite && isRecentForNotification(timestamp)) {
                onNotifyFavorite(
                    targetConversationID,
                    displayName,
                    relationship?.isFavorite == true
                )
            }
            admitted
        } catch (e: Exception) {
            Log.w(TAG, "Failed to handle Nostr favorite notification: ${e.message}")
            false
        }
    }
}
