package com.bitchat.android.nostr

import com.bitchat.android.invite.FriendInvite
import com.bitchat.android.invite.FriendInviteSupport
import com.bitchat.android.ui.AppStrings
import com.bitchat.android.ui.appStrings
import com.bitchat.android.ui.notice
import android.app.Application
import android.util.Log
import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.PrivateMessagePacket
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.service.notifications.NotificationFocusState
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.SeenMessageStore
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.PrivateMessageOrigin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Date

class NostrDirectMessageHandler(
    private val application: Application,
    private val state: ChatState,
    private val privateChatManager: PrivateChatManager,
    private val updateDeliveryStatus: (String, DeliveryStatus) -> Unit,
    private val scope: CoroutineScope,
    private val repo: GeohashRepository,
    private val dataManager: com.bitchat.android.services.DataManager,
    private val seenStoreProvider: () -> SeenMessageStore = {
        SeenMessageStore.getInstance(application)
    },
    private val onGroupMessage: (payload: ByteArray) -> Unit = {},
    private val onGroupState: (
        type: NoisePayloadType,
        payload: ByteArray,
        senderPubkeyHex: String
    ) -> Unit = { _, _, _ -> },
    private val contactNameProvider: (String) -> String? = { conversationID ->
        conversationID
            .takeIf(ContactDirectory::isContactConversationID)
            ?.let { ContactDirectory.resolve(it).displayName }
    },
    private val peerInteropStore: NostrPeerInteropStore = NostrPeerInteropStore.shared,
    private val nostrTransportProvider: () -> NostrTransport = {
        NostrTransport.getInstance(application)
    },
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    private val isAppInBackground: () -> Boolean = NotificationFocusState::isAppInBackground,
    private val myPeerIDProvider: () -> String = {
        MeshServiceHolder.unifiedMeshService?.myPeerID.orEmpty()
    },
    private val onNotifyPrivateMessage: (
        conversationID: String,
        senderNickname: String,
        message: BitchatMessage
    ) -> Unit = { _, _, _ -> },
    private val onNotifyFavorite: (
        conversationID: String,
        senderNickname: String,
        isMutual: Boolean
    ) -> Unit = { _, _, _ -> },
    private val decryptionDispatcher: CoroutineDispatcher? = null,
    private val strings: AppStrings = application.appStrings()
) {
    companion object {
        private const val TAG = "NostrDirectMessageHandler"
        private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")
        private const val NOTIFICATION_WINDOW_SECONDS = 24L * 60L * 60L
    }

    private fun isRecentForNotification(timestamp: Date): Boolean {
        val ageSeconds = clockSeconds() - (timestamp.time / 1000L)
        return ageSeconds <= NOTIFICATION_WINDOW_SECONDS
    }

    private val seenStore by lazy(seenStoreProvider)
    private val processingOrderMutex = Mutex()

    // Simple event deduplication matching NostrEventDeduplicator capacity.
    private val processedIds = ArrayDeque<String>()
    private val seen = HashSet<String>()
    private val max = com.bitchat.android.util.AppConstants.Nostr.DEFAULT_DEDUP_CAPACITY

    private fun dedupe(id: String): Boolean {
        if (seen.contains(id)) return true
        seen.add(id)
        processedIds.addLast(id)
        if (processedIds.size > max) {
            val old = processedIds.removeFirst()
            seen.remove(old)
        }
        return false
    }

    fun onGiftWrap(giftWrap: NostrEvent, geohash: String, identity: NostrIdentity) {
        scope.launch {
            try {
                // Do not consume dedupe budget for gift wraps not addressed to this identity.
                if (!NostrProtocol.isGiftWrapAddressed(giftWrap, identity.publicKeyHex)) {
                    return@launch
                }
                if (dedupe(giftWrap.id)) return@launch

                if (decryptionDispatcher != null) {
                    processingOrderMutex.withLock {
                        processGiftWrap(giftWrap, geohash, identity)
                    }
                } else {
                    processGiftWrap(giftWrap, geohash, identity)
                }
            } catch (e: Exception) {
                Log.e(TAG, "onGiftWrap error: ${e.message}")
            }
        }
    }

    private suspend fun processGiftWrap(giftWrap: NostrEvent, geohash: String, identity: NostrIdentity) {
        val nowSec = clockSeconds()
        if (!NostrTimestampPolicy.isAcceptableGiftWrapTimestamp(giftWrap.createdAt, nowSec)) {
            Log.v(TAG, "Ignoring gift wrap with implausible created_at")
            return
        }

        val decrypted = if (decryptionDispatcher != null) {
            withContext(decryptionDispatcher) {
                NostrProtocol.decryptPrivateMessageDetailed(giftWrap, identity)
            }
        } else {
            NostrProtocol.decryptPrivateMessageDetailed(giftWrap, identity)
        }
        if (decrypted == null) {
            Log.w(TAG, "Failed to decrypt Nostr message")
            return
        }

        if (!NostrTimestampPolicy.isPlausibleRumorTimestamp(decrypted.timestamp, nowSec)) {
            Log.w(TAG, "Dropping Nostr DM with implausible rumor timestamp")
            return
        }

        val content = decrypted.content
        val senderPubkey = decrypted.senderPubkey.lowercase()
        val rumorTimestamp = decrypted.timestamp

        // If sender is blocked for geohash contexts, drop any events from this pubkey.
        // Applies to both geohash DMs (geohash != "") and account DMs (geohash == "").
        if (dataManager.isGeohashUserBlocked(senderPubkey)) return

        val messageTimestamp = Date(rumorTimestamp * 1000L)

        // NIP-17 senders also wrap a copy to themselves. A copy from another client on
        // this account is our own outgoing message, never a DM from a peer.
        if (senderPubkey == identity.publicKeyHex.lowercase()) {
            if (geohash.isEmpty()) {
                handleAccountSelfCopy(decrypted, content, senderPubkey, messageTimestamp)
            }
            return
        }

        if (geohash.isEmpty()) {
            handleAccountDm(
                decrypted = decrypted,
                content = content,
                senderPubkey = senderPubkey,
                messageTimestamp = messageTimestamp,
                recipientIdentity = identity
            )
        } else {
            handleGeohashDm(
                content = content,
                senderPubkey = senderPubkey,
                geohash = geohash,
                messageTimestamp = messageTimestamp,
                recipientIdentity = identity
            )
        }
    }

    /**
     * Resolves an account DM peer's conversation ID and interop alias key.
     *
     * Saved favorites resolve directly to `contact_<fp>` via exact 64-hex lookup (never a 16-hex
     * prefix scan). Non-favorites default to `nostr_<16hex>` and fall back to disjoint
     * `nostr_<64hex>` whenever a legacy geohash thread or another account peer claims that 16-hex
     * prefix (or a `nostr_<64hex>` thread is already active).
     */
    private fun resolveAccountConversation(pubkeyHex: String): Pair<String, String> {
        val normalizedPubkey = pubkeyHex.trim().lowercase()
        val aliasKey = AccountNostrConversations.selectAliasKey(normalizedPubkey, peerInteropStore)
        val noiseKey = runCatching {
            FavoritesPersistenceService.shared.findNoiseKey(normalizedPubkey)
        }.getOrNull()
        val conversationID = noiseKey?.let(ContactIdentityResolver::contactConversationIdForNoiseKey)
            ?: aliasKey
        return conversationID to aliasKey
    }

    /**
     * Records a plain NIP-17 message that this account sent from another client as outgoing
     * history in the conversation with its actual recipient. BitChat-framed self-copies carry
     * control packets rather than history and are dropped.
     */
    private suspend fun handleAccountSelfCopy(
        decrypted: NostrProtocol.DecryptedPrivateMessage,
        content: String,
        localPubkey: String,
        messageTimestamp: Date
    ) {
        if (!isAcceptablePlainNip17Content(content)) return
        // Our own copy of a message sent from this device is already in the conversation.
        if (peerInteropStore.isOwnOutgoingRumor(decrypted.rumorId)) return
        val peerPubkey = decrypted.firstPeerRecipientPubkey(localPubkey) ?: return
        if (dataManager.isGeohashUserBlocked(peerPubkey)) return

        val (conversationID, aliasKey) = resolveAccountConversation(peerPubkey)
        peerInteropStore.recordAccountDmAlias(aliasKey, peerPubkey)
        // Our other client reached this peer with plain NIP-17, so a reply from here should too,
        // unless they are already known to speak BitChat framing.
        if (peerInteropStore.mode(peerPubkey) == null &&
            runCatching { FavoritesPersistenceService.shared.findNoiseKey(peerPubkey) }.getOrNull() == null
        ) {
            peerInteropStore.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, peerPubkey)
        }

        val messageId = deriveStandardNip17MessageId(decrypted, localPubkey, content)
        val existingMessages = state.getPrivateChatsValue()[conversationID] ?: emptyList()
        if (existingMessages.any { it.id == messageId }) return

        val message = BitchatMessage(
            id = messageId,
            sender = state.getNicknameValue(),
            content = content,
            type = BitchatMessageType.Message,
            timestamp = messageTimestamp,
            isRelay = false,
            isPrivate = true,
            recipientNickname = senderDisplayName(conversationID, peerPubkey, geohash = ""),
            // Set to this device's peer ID when stored, like messages sent from here.
            senderPeerID = null,
            senderNostrPubkey = localPubkey,
            // Plain NIP-17 clients never acknowledge, so "sent" is the most that is known.
            deliveryStatus = DeliveryStatus.Sent,
            author = MessageAuthor.Me
        )
        withContext(Dispatchers.Main) {
            privateChatManager.recordOutgoingCopyDurably(conversationID, message)
        }
    }

    private fun isAcceptablePlainNip17Content(content: String): Boolean =
        !content.startsWith("bitchat1:") &&
            !content.startsWith("verify:") &&
            content.isNotBlank() &&
            NostrProtocol.fitsStandardNip17Plaintext(content)

    private suspend fun handleAccountDm(
        decrypted: NostrProtocol.DecryptedPrivateMessage,
        content: String,
        senderPubkey: String,
        messageTimestamp: Date,
        recipientIdentity: NostrIdentity
    ) {
        if (!content.startsWith("bitchat1:")) {
            // Standard NIP-17 / NIP-44 v2 plaintext DM from an external Nostr client
            // (Damus, Amethyst, Primal, 0xchat, etc.).
            if (!isAcceptablePlainNip17Content(content)) return

            val (conversationID, aliasKey) = resolveAccountConversation(senderPubkey)

            peerInteropStore.recordAccountDmAlias(aliasKey, senderPubkey)
            peerInteropStore.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, senderPubkey)

            val messageId = deriveStandardNip17MessageId(decrypted, senderPubkey, content)
            val existingMessages = state.getPrivateChatsValue()[conversationID] ?: emptyList()
            if (existingMessages.any { it.id == messageId }) return

            val senderNickname = senderDisplayName(conversationID, senderPubkey, geohash = "")
            val message = BitchatMessage(
                id = messageId,
                sender = senderNickname,
                content = content,
                type = BitchatMessageType.Message,
                timestamp = messageTimestamp,
                isRelay = false,
                isPrivate = true,
                recipientNickname = state.getNicknameValue(),
                senderPeerID = conversationID,
                senderNostrPubkey = senderPubkey,
                deliveryStatus = DeliveryStatus.Delivered(
                    to = state.getNicknameValue().ifBlank { "Unknown" },
                    at = Date()
                )
            )
            val suppressUnread = seenStore.hasBeenReadLocally(messageId)
            val admitted = withContext(Dispatchers.Main) {
                privateChatManager.handleIncomingPrivateMessageDurably(
                    message = message,
                    suppressUnread = suppressUnread,
                    origin = PrivateMessageOrigin.NOSTR
                )
            }
            if (admitted &&
                !suppressUnread &&
                isRecentForNotification(messageTimestamp) &&
                com.bitchat.android.services.ReactionNotificationPolicy.shouldNotify(
                    message,
                    myPeerIDProvider()
                )
            ) {
                onNotifyPrivateMessage(conversationID, senderNickname, message)
            }
            // Standard NIP-17 clients do NOT speak BitChat DELIVERED / READ_RECEIPT packets.
            return
        }

        val packet = decodeEmbeddedBitChatPacket(content) ?: return
        val detectedMode = if (decrypted.format == NostrProtocol.EnvelopeFormat.NIP44_V2) {
            NostrPeerWireMode.BITCHAT_NIP44_V2
        } else {
            NostrPeerWireMode.BITCHAT_LEGACY_V2
        }

        if (packet.type == com.bitchat.android.protocol.MessageType.GROUP_MESSAGE.value) {
            peerInteropStore.recordMode(detectedMode, senderPubkey)
            onGroupMessage(packet.payload)
            return
        }
        if (packet.type != com.bitchat.android.protocol.MessageType.NOISE_ENCRYPTED.value) return

        val noisePayload = NoisePayload.decode(packet.payload) ?: return

        if (noisePayload.type == NoisePayloadType.GROUP_INVITE ||
            noisePayload.type == NoisePayloadType.GROUP_KEY_UPDATE
        ) {
            peerInteropStore.recordMode(detectedMode, senderPubkey)
            onGroupState(noisePayload.type, noisePayload.data, senderPubkey)
            return
        }

        val (conversationID, aliasKey) = resolveAccountConversation(senderPubkey)

        // Account mailbox DM: record alias in NostrPeerInteropStore (never GeohashConversationRegistry).
        peerInteropStore.recordAccountDmAlias(aliasKey, senderPubkey)
        peerInteropStore.recordMode(detectedMode, senderPubkey)

        processNoisePayload(
            payload = noisePayload,
            conversationID = conversationID,
            timestamp = messageTimestamp,
            senderPubkey = senderPubkey,
            recipientIdentity = recipientIdentity,
            geohash = ""
        )
    }

    private suspend fun handleGeohashDm(
        content: String,
        senderPubkey: String,
        geohash: String,
        messageTimestamp: Date,
        recipientIdentity: NostrIdentity
    ) {
        // Geohash DMs accept both LEGACY_V2 and NIP44_V2 outer wraps for bitchat1: payloads,
        // never process account plaintext DMs, and never contaminate account NostrPeerInteropStore.
        if (!content.startsWith("bitchat1:")) return
        val packet = decodeEmbeddedBitChatPacket(content) ?: return

        // Groups belong strictly to the account identity.
        if (packet.type == com.bitchat.android.protocol.MessageType.GROUP_MESSAGE.value) return
        if (packet.type != com.bitchat.android.protocol.MessageType.NOISE_ENCRYPTED.value) return

        val noisePayload = NoisePayload.decode(packet.payload) ?: return
        val isSupportedGeohashPayload = when (noisePayload.type) {
            NoisePayloadType.PRIVATE_MESSAGE,
            NoisePayloadType.DELIVERED,
            NoisePayloadType.READ_RECEIPT,
            NoisePayloadType.FILE_TRANSFER -> true
            else -> false
        }
        if (!isSupportedGeohashPayload) return

        // Self-describing geohash DM key stays disjoint from account nostr_<16hex> and contact_<fp>.
        val conversationID = ContactIdentityResolver.geohashDmConversationId(geohash, senderPubkey) ?: return

        processNoisePayload(
            payload = noisePayload,
            conversationID = conversationID,
            timestamp = messageTimestamp,
            senderPubkey = senderPubkey,
            recipientIdentity = recipientIdentity,
            geohash = geohash
        )
    }

    private fun recordGeohashParticipant(geohash: String, senderPubkey: String, timestamp: Date) {
        if (geohash.isEmpty()) return
        // Ensure sender appears in geohash people list even if they haven't posted publicly yet
        val cached = repo.getCachedNickname(senderPubkey)
        if (cached == null) {
            val base = repo.displayNameForNostrPubkeyUI(senderPubkey).substringBefore("#")
            repo.cacheNickname(senderPubkey, base)
        }
        repo.updateParticipant(geohash, senderPubkey, timestamp)
    }

    private fun deriveStandardNip17MessageId(
        decrypted: NostrProtocol.DecryptedPrivateMessage,
        senderPubkey: String,
        content: String
    ): String {
        val candidate = decrypted.rumorId.trim().lowercase()
        if (HEX_64_REGEX.matches(candidate)) {
            return candidate
        }
        val fallbackInput = "nip17|$senderPubkey|${decrypted.timestamp}|$content"
        return MessageDigest.getInstance("SHA-256")
            .digest(fallbackInput.toByteArray(Charsets.UTF_8))
            .toHexString()
    }

    private fun decodeEmbeddedBitChatPacket(content: String): BitchatPacket? {
        val base64Content = content.removePrefix("bitchat1:")
        val packetData = NostrEmbeddedPacketDecoder.decodeBounded(base64Content) ?: return null
        return BitchatPacket.fromBinaryData(packetData)
    }

    /**
     * Account DMs from a known contact carry that contact's nickname; the geohash display name is
     * scoped to location channels and is "anon" for anyone who never posted in one. Geohash DMs
     * use per-geohash identities, so they keep the geohash name.
     */
    private fun senderDisplayName(conversationID: String, senderPubkey: String, geohash: String): String {
        if (geohash.isEmpty()) {
            contactNameProvider(conversationID)?.takeIf { it.isNotBlank() }?.let { return it }
            // Geohash nicknames ("anon#…") belong to location personas, never to the account
            // identity, so an unnamed account peer is labelled by its own key.
            AccountNostrConversations.shortNpub(senderPubkey)?.let { return it }
        }
        return repo.displayNameForNostrPubkeyUI(senderPubkey)
    }

    private suspend fun processNoisePayload(
        payload: NoisePayload,
        conversationID: String,
        timestamp: Date,
        senderPubkey: String,
        recipientIdentity: NostrIdentity,
        geohash: String
    ) {
        val isGeohashDm = geohash.isNotEmpty()
        when (payload.type) {
            NoisePayloadType.PRIVATE_MESSAGE -> {
                val pm = PrivateMessagePacket.decode(payload.data) ?: return

                val favoriteControl = FavoriteControlMessage.parse(pm.content)
                if (favoriteControl != null) {
                    val admitted = handleFavoriteControl(
                        control = favoriteControl,
                        rawContent = pm.content,
                        conversationID = conversationID,
                        senderNickname = senderDisplayName(conversationID, senderPubkey, geohash),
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
                recordGeohashParticipant(geohash, senderPubkey, timestamp)
                val senderNickname = senderDisplayName(conversationID, senderPubkey, geohash)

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
                    com.bitchat.android.services.AppStateStore.isViewingPrivateConversation(conversationID)
                if (isViewing && !suppressUnread) {
                    sendReadReceipt(pm.messageID, senderPubkey, recipientIdentity, isGeohashDm)
                    seenStore.markReadLocally(pm.messageID)
                    seenStore.markReadReceiptSent(pm.messageID)
                } else if (
                    !suppressUnread &&
                    isRecentForNotification(timestamp) &&
                    com.bitchat.android.services.ReactionNotificationPolicy.shouldNotify(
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
                    com.bitchat.android.services.MessageRouter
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
                    com.bitchat.android.services.MessageRouter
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
                    recordGeohashParticipant(geohash, senderPubkey, timestamp)
                    val senderNickname = senderDisplayName(conversationID, senderPubkey, geohash)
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
                    Log.w(TAG, "Failed to decode Nostr file transfer")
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
