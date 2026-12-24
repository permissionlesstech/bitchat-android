package com.bitchat.android.nostr.dm

import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.SeenMessageStore
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.NoisePayload
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.nostr.geohash.GeohashRepository
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.protocol.toHexString
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.PrivateMessageOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Date

/**
 * Takes in decrypted DMs that were sent to the account identity: BitChat packets, plain NIP-17
 * messages from other Nostr clients, and copies of our own messages from other devices.
 */
internal class AccountDmReceiver(
    private val state: ChatState,
    private val privateChatManager: PrivateChatManager,
    private val repo: GeohashRepository,
    private val dataManager: com.bitchat.android.services.DataManager,
    private val peerInteropStore: NostrPeerInteropStore,
    private val senderNames: NostrDmSenderNames,
    private val noisePayloads: NoisePayloadProcessor,
    seenStore: Lazy<SeenMessageStore>,
    private val onGroupMessage: (payload: ByteArray) -> Unit,
    private val onGroupState: (
        type: NoisePayloadType,
        payload: ByteArray,
        senderPubkeyHex: String
    ) -> Unit,
    private val myPeerIDProvider: () -> String,
    private val isRecentForNotification: (Date) -> Boolean,
    private val onNotifyPrivateMessage: (
        conversationID: String,
        senderNickname: String,
        message: BitchatMessage
    ) -> Unit
) {
    private companion object {
        val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")
    }

    private val seenStore by seenStore

    /**
     * Records a plain NIP-17 message that this account sent from another client as outgoing
     * history in the conversation with its actual recipient. BitChat-framed self-copies carry
     * control packets rather than history and are dropped.
     */
    suspend fun handleAccountSelfCopy(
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

        val peerConvKey = "nostr_${peerPubkey.take(16)}"
        // Location-channel DMs use per-geohash identities and must never mix with the account.
        if (GeohashConversationRegistry.get(peerConvKey) != null) return
        peerInteropStore.recordAccountDmAlias(peerConvKey, peerPubkey)
        // Our other client reached this peer with plain NIP-17, so a reply from here should too,
        // unless they are already known to speak BitChat framing.
        if (peerInteropStore.mode(peerPubkey) == null &&
            runCatching { FavoritesPersistenceService.shared.findNoiseKey(peerPubkey) }.getOrNull() == null
        ) {
            peerInteropStore.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, peerPubkey)
        }

        val conversationID = ContactDirectory.canonicalConversationId(peerConvKey)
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
            recipientNickname = senderNames.senderDisplayName(conversationID, peerPubkey, geohash = ""),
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

    suspend fun handleAccountDm(
        decrypted: NostrProtocol.DecryptedPrivateMessage,
        content: String,
        senderPubkey: String,
        convKey: String,
        messageTimestamp: Date,
        recipientIdentity: NostrIdentity
    ) {
        if (!content.startsWith("bitchat1:")) {
            // Standard NIP-17 / NIP-44 v2 plaintext DM from an external Nostr client
            // (Damus, Amethyst, Primal, 0xchat, etc.).
            if (!isAcceptablePlainNip17Content(content)) return

            peerInteropStore.recordMode(NostrPeerWireMode.STANDARD_NIP17_PLAINTEXT, senderPubkey)
            peerInteropStore.recordAccountDmAlias(convKey, senderPubkey)

            val conversationID = ContactDirectory.canonicalConversationId(convKey)
            val messageId = deriveStandardNip17MessageId(decrypted, senderPubkey, content)
            val existingMessages = state.getPrivateChatsValue()[conversationID] ?: emptyList()
            if (existingMessages.any { it.id == messageId }) return

            val senderNickname = senderNames.senderDisplayName(conversationID, senderPubkey, geohash = "")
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
                com.bitchat.android.conversations.ReactionNotificationPolicy.shouldNotify(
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
        peerInteropStore.recordMode(detectedMode, senderPubkey)

        if (noisePayload.type == NoisePayloadType.GROUP_INVITE ||
            noisePayload.type == NoisePayloadType.GROUP_KEY_UPDATE
        ) {
            onGroupState(noisePayload.type, noisePayload.data, senderPubkey)
            return
        }

        // Account mailbox DM: record alias in NostrPeerInteropStore (never GeohashConversationRegistry).
        peerInteropStore.recordAccountDmAlias(convKey, senderPubkey)
        repo.putNostrKeyMapping(convKey, senderPubkey)

        val conversationID = ContactDirectory.canonicalConversationId(convKey)
        val senderNickname = senderNames.senderDisplayName(conversationID, senderPubkey, geohash = "")

        noisePayloads.processNoisePayload(
            payload = noisePayload,
            conversationID = conversationID,
            senderNickname = senderNickname,
            timestamp = messageTimestamp,
            senderPubkey = senderPubkey,
            recipientIdentity = recipientIdentity,
            isGeohashDm = false
        )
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
}
