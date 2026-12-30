package com.bitchat.android.nostr

import android.util.Base64
import android.util.Log
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.model.PrivateMessagePacket
import com.bitchat.android.model.NoisePayloadType
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.services.ContactIdentityResolver
import java.security.SecureRandom
import java.util.*

/**
 * BitChat-over-Nostr Adapter
 */
object NostrEmbeddedBitChat {
    
    private const val TAG = "NostrEmbeddedBitChat"
    private const val SENDER_ID_SIZE = 8
    private val secureRandom = SecureRandom()
    
    /**
     * Build a `bitchat1:` base64url-encoded BitChat packet carrying a private message for Nostr DMs.
     */
    fun encodePMForNostr(
        content: String,
        messageID: String,
        recipientPeerID: String,
        senderPeerID: String
    ): String? {
        try {
            val payload = privateMessagePayload(content, messageID) ?: return null
            
            // Determine 8-byte recipient ID to embed
            val recipientIDHex = normalizeRecipientPeerID(recipientPeerID)
            
            val packet = BitchatPacket(
                version = 1u,
                type = MessageType.NOISE_ENCRYPTED.value,
                senderID = hexStringToByteArray(senderPeerID),
                recipientID = hexStringToByteArray(recipientIDHex),
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS
            )
            
            val data = packet.toBinaryData() ?: return null
            return "bitchat1:" + base64URLEncode(data)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to encode PM for Nostr: ${e.message}")
            return null
        }
    }
    
    /**
     * Build a `bitchat1:` base64url-encoded BitChat packet carrying a delivery/read ack for Nostr DMs.
     */
    fun encodeAckForNostr(
        type: NoisePayloadType,
        messageID: String,
        recipientPeerID: String,
        senderPeerID: String
    ): String? {
        if (type != NoisePayloadType.DELIVERED && type != NoisePayloadType.READ_RECEIPT) {
            return null
        }
        
        try {
            val payload = ByteArray(1 + messageID.toByteArray(Charsets.UTF_8).size)
            payload[0] = type.value.toByte()
            val messageIDBytes = messageID.toByteArray(Charsets.UTF_8)
            System.arraycopy(messageIDBytes, 0, payload, 1, messageIDBytes.size)
            
            val recipientIDHex = normalizeRecipientPeerID(recipientPeerID)
            
            val packet = BitchatPacket(
                version = 1u,
                type = MessageType.NOISE_ENCRYPTED.value,
                senderID = hexStringToByteArray(senderPeerID),
                recipientID = hexStringToByteArray(recipientIDHex),
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS
            )
            
            val data = packet.toBinaryData() ?: return null
            return "bitchat1:" + base64URLEncode(data)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to encode ACK for Nostr: ${e.message}")
            return null
        }
    }
    
    /**
     * Build a `bitchat1:` ACK (delivered/read) without an embedded recipient peer ID (geohash DMs).
     * The sender ID is random per envelope; see [unlinkableSenderID].
     */
    fun encodeAckForNostrNoRecipient(
        type: NoisePayloadType,
        messageID: String
    ): String? {
        if (type != NoisePayloadType.DELIVERED && type != NoisePayloadType.READ_RECEIPT) {
            return null
        }
        
        try {
            val payload = ByteArray(1 + messageID.toByteArray(Charsets.UTF_8).size)
            payload[0] = type.value.toByte()
            val messageIDBytes = messageID.toByteArray(Charsets.UTF_8)
            System.arraycopy(messageIDBytes, 0, payload, 1, messageIDBytes.size)
            
            val packet = BitchatPacket(
                version = 1u,
                type = MessageType.NOISE_ENCRYPTED.value,
                senderID = unlinkableSenderID(),
                recipientID = null, // No recipient for geohash DMs
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS
            )
            
            val data = packet.toBinaryData() ?: return null
            return "bitchat1:" + base64URLEncode(data)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to encode ACK for Nostr (no recipient): ${e.message}")
            return null
        }
    }
    
    /**
     * Build a `bitchat1:` payload without an embedded recipient peer ID (used for geohash DMs).
     * The sender ID is random per envelope; see [unlinkableSenderID].
     */
    fun encodePMForNostrNoRecipient(
        content: String,
        messageID: String
    ): String? {
        try {
            val payload = privateMessagePayload(content, messageID) ?: return null
            
            val packet = BitchatPacket(
                version = 1u,
                type = MessageType.NOISE_ENCRYPTED.value,
                senderID = unlinkableSenderID(),
                recipientID = null, // No recipient for geohash DMs
                timestamp = System.currentTimeMillis().toULong(),
                payload = payload,
                signature = null,
                ttl = com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS
            )
            
            val data = packet.toBinaryData() ?: return null
            return "bitchat1:" + base64URLEncode(data)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to encode PM for Nostr (no recipient): ${e.message}")
            return null
        }
    }
    
    /** Wraps what a mini app says in the private chat with the person who owns [recipientPubkeyHex]. */
    fun encodeMiniAppFrameForNostr(
        frame: ByteArray,
        recipientPubkeyHex: String,
        senderPeerID: String
    ): String? = encodeGroupPacket(
        MessageType.NOISE_ENCRYPTED,
        byteArrayOf(NoisePayloadType.MINI_APP.value.toByte()) + frame,
        recipientPubkeyHex,
        senderPeerID
    )

    /** Wraps a signed private-group state or key request for the member who owns [recipientPubkeyHex]. */
    fun encodeGroupStateForNostr(
        type: NoisePayloadType,
        payload: ByteArray,
        recipientPubkeyHex: String,
        senderPeerID: String
    ): String? {
        if (type != NoisePayloadType.GROUP_INVITE && type != NoisePayloadType.GROUP_KEY_UPDATE) {
            return null
        }
        return encodeGroupPacket(
            MessageType.NOISE_ENCRYPTED,
            byteArrayOf(type.value.toByte()) + payload,
            recipientPubkeyHex,
            senderPeerID
        )
    }

    /** Wraps an already encrypted private-group message for one member. */
    fun encodeGroupMessageForNostr(
        payload: ByteArray,
        recipientPubkeyHex: String,
        senderPeerID: String
    ): String? =
        encodeGroupPacket(MessageType.GROUP_MESSAGE, payload, recipientPubkeyHex, senderPeerID)

    private fun encodeGroupPacket(
        type: MessageType,
        payload: ByteArray,
        recipientPubkeyHex: String,
        senderPeerID: String
    ): String? = try {
        BitchatPacket(
            version = if (payload.size > 0xffff) 2u else 1u,
            type = type.value,
            senderID = hexStringToByteArray(senderPeerID),
            recipientID = hexStringToByteArray(recipientPubkeyHex.take(2 * SENDER_ID_SIZE)),
            timestamp = System.currentTimeMillis().toULong(),
            payload = payload,
            signature = null,
            ttl = com.bitchat.android.util.AppConstants.MESSAGE_TTL_HOPS
        ).toBinaryData()?.let { "bitchat1:" + base64URLEncode(it) }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to encode group payload for Nostr: ${e.message}")
        null
    }

    /**
     * Only media references and cryptographically verified Ed25519-co-signed `[FAVORITED]`
     * acceptance bundles may exceed 255 bytes (`0x02` extended TLV, matching iOS `Packets.swift`).
     * Plain text keeps the 255-byte `0x01` limit so older clients never silently drop long messages.
     */
    internal fun allowsExtendedEncodingOverNostr(content: String): Boolean {
        if (RemoteMediaReference.parse(content) != null) return true
        return content.startsWith("[FAVORITED]:") &&
            content.contains(":ed25519=") &&
            com.bitchat.android.invite.FriendInvite.parseFavoriteAcceptancePayload(
                content = content,
                expectedSenderPubkeyHex = null,
                nickname = ""
            ) != null
    }

    private fun privateMessagePayload(content: String, messageID: String): ByteArray? {
        val tlv = PrivateMessagePacket(messageID = messageID, content = content)
            .encode(allowExtendedContent = allowsExtendedEncodingOverNostr(content))
            ?: return null
        return byteArrayOf(NoisePayloadType.PRIVATE_MESSAGE.value.toByte()) + tlv
    }

    /**
     * Sender ID for the recipient-less envelopes above. They go out under a
     * per-geohash identity (and as the acks for inbound account DMs), where no
     * receiver reads this field: iOS and Android both key these conversations
     * on the Nostr sender pubkey. The mesh peer ID must never go here: it is the
     * stable Noise fingerprint prefix, so anyone who DMs a geohash identity (and
     * gets the automatic DELIVERED ack back) could link that persona to the
     * device and to its other geohash personas. Fresh random bytes per envelope
     * keep even our own envelopes unlinkable.
     */
    private fun unlinkableSenderID(): ByteArray =
        ByteArray(SENDER_ID_SIZE).also { secureRandom.nextBytes(it) }

    /**
     * Normalize recipient peer ID (matches iOS implementation)
     */
    private fun normalizeRecipientPeerID(recipientPeerID: String): String {
        val clean = recipientPeerID.trim().lowercase()
        return when {
            ContactIdentityResolver.isNoiseKeyHex(clean) ->
                ContactIdentityResolver.peerIdForNoiseKeyHex(clean) ?: clean
            ContactIdentityResolver.isMeshPeerId(clean) -> clean
            else -> recipientPeerID
        }
    }
    
    /**
     * Base64url encode without padding (matches iOS implementation)
     */
    private fun base64URLEncode(data: ByteArray): String {
        val b64 = Base64.encodeToString(data, Base64.NO_WRAP)
        return b64
            .replace("+", "-")
            .replace("/", "_")
            .replace("=", "")
    }
    
    /**
     * Convert hex string to byte array
     */
    private fun hexStringToByteArray(hexString: String): ByteArray =
        MeshPacketUtils.hexStringToByteArray(hexString)
}
