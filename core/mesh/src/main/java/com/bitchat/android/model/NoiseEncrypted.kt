package com.bitchat.android.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Noise encrypted payload types and handling - 100% compatible with iOS SimplifiedBluetoothService
 * 
 * This handles all encrypted content that goes through noiseEncrypted packets:
 * - Private messages with TLV encoding
 * - Delivery acknowledgments
 * - Read receipts
 * - Future encrypted payload types
 */

/**
 * Types of payloads embedded within noiseEncrypted messages
 * Matches iOS NoisePayloadType exactly
 */
enum class NoisePayloadType(val value: UByte) {
    PRIVATE_MESSAGE(0x01u),     // Private chat message with TLV encoding
    READ_RECEIPT(0x02u),        // Message was read
    DELIVERED(0x03u),           // Message was delivered
    GROUP_INVITE(0x06u),        // Admin-signed private-group state
    GROUP_KEY_UPDATE(0x07u),    // Admin-signed roster or key change, or a key request
    VOICE_FRAME(0x08u),         // Ephemeral live push-to-talk frame
    VIDEO_FRAME(0x0Au),         // Ephemeral live video packet
    VERIFY_CHALLENGE(0x10u),    // Verification challenge
    VERIFY_RESPONSE(0x11u),     // Verification response
    FILE_TRANSFER(0x20u),
    /** Authenticated capabilities + Ed25519 binding for the current Noise generation. */
    PEER_STATE(0x21u),
    // Cashu nearby payments, shared with the Cashu wallet app; see docs/cashu-nearby.md.
    CASHU_OFFER(0x30u),
    CASHU_TOKEN(0x31u),
    CASHU_RECEIPT(0x32u),
    CASHU_SELECT(0x33u),
    CASHU_VERIFY(0x34u);


    companion object {
        // #1434 prerelease iOS builds briefly emitted private files as 0x09. Keep this
        // decode-only: every NoisePayload constructed by Android still encodes FILE_TRANSFER as
        // its canonical 0x20 value, so the compatibility alias cannot leak into new traffic.
        private val PRERELEASE_FILE_TRANSFER_RAW_VALUE = 0x09u.toUByte()

        fun fromValue(value: UByte): NoisePayloadType? {
            return if (value == PRERELEASE_FILE_TRANSFER_RAW_VALUE) {
                FILE_TRANSFER
            } else {
                values().find { it.value == value }
            }
        }
    }
}

/**
 * Helper class for creating and parsing Noise payloads
 * Matches iOS NoisePayload helper exactly
 */
@Parcelize
data class NoisePayload(
    val type: NoisePayloadType,
    val data: ByteArray
) : Parcelable {

    /**
     * Encode payload with type prefix - exactly like iOS
     * Format: [type_byte][payload_data]
     */
    fun encode(): ByteArray {
        val result = ByteArray(1 + data.size)
        result[0] = type.value.toByte()
        data.copyInto(result, destinationOffset = 1)
        return result
    }

    companion object {
        /**
         * Decode payload from data - exactly like iOS
         * Expects: [type_byte][payload_data]
         */
        fun decode(data: ByteArray): NoisePayload? {
            if (data.isEmpty()) return null
            
            val typeValue = data[0].toUByte()
            val type = NoisePayloadType.fromValue(typeValue) ?: return null
            
            // Extract payload data (remaining bytes after type byte)
            val payloadData = if (data.size > 1) {
                data.copyOfRange(1, data.size)
            } else {
                ByteArray(0)
            }
            
            return NoisePayload(type, payloadData)
        }
    }

    // Override equals and hashCode since we use ByteArray
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        
        other as NoisePayload
        
        if (type != other.type) return false
        if (!data.contentEquals(other.data)) return false
        
        return true
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}

/**
 * Private message packet with TLV encoding - matches iOS PrivateMessagePacket exactly
 */
@Parcelize
data class PrivateMessagePacket(
    val messageID: String,
    val content: String
) : Parcelable {

    private enum class TLVType(val value: Byte, val lengthBytes: Int) {
        MESSAGE_ID(0x00, lengthBytes = 1),
        CONTENT(0x01, lengthBytes = 1),
        /** Content too long for [CONTENT]. Clients that predate it drop the whole message. */
        EXTENDED_CONTENT(0x02, lengthBytes = 2);

        companion object {
            fun fromValue(value: Byte): TLVType? = entries.find { it.value == value }
        }
    }

    /**
     * Encode to TLV binary data: `[type][length][value]` for each field, lengths big-endian.
     *
     * Returns null if a field does not fit. [allowExtendedContent] opts in to content beyond
     * 255 bytes, which older clients cannot read.
     */
    fun encode(allowExtendedContent: Boolean = false): ByteArray? {
        val messageIDData = messageID.toByteArray(Charsets.UTF_8)
        val contentData = content.toByteArray(Charsets.UTF_8)
        if (messageIDData.size > MAX_SHORT_VALUE_BYTES) return null
        val contentType = when {
            contentData.size <= MAX_SHORT_VALUE_BYTES -> TLVType.CONTENT
            allowExtendedContent && contentData.size <= MAX_EXTENDED_CONTENT_BYTES ->
                TLVType.EXTENDED_CONTENT
            else -> return null
        }
        return field(TLVType.MESSAGE_ID, messageIDData) + field(contentType, contentData)
    }

    private fun field(type: TLVType, value: ByteArray): ByteArray {
        val length = ByteArray(type.lengthBytes) { index ->
            (value.size ushr (8 * (type.lengthBytes - 1 - index))).toByte()
        }
        return byteArrayOf(type.value) + length + value
    }

    companion object {
        private const val MAX_SHORT_VALUE_BYTES = 255
        const val MAX_EXTENDED_CONTENT_BYTES = 16_000

        /** Longest text every client can read in a private message, in UTF-8 bytes. */
        const val MAX_PLAIN_CONTENT_BYTES = MAX_SHORT_VALUE_BYTES

        /** Decode from TLV binary data. Unknown, repeated or malformed fields reject the message. */
        fun decode(data: ByteArray): PrivateMessagePacket? {
            var offset = 0
            var messageID: String? = null
            var content: String? = null

            while (offset + 2 <= data.size) {
                val type = TLVType.fromValue(data[offset]) ?: return null
                offset += 1

                if (offset + type.lengthBytes > data.size) return null
                var length = 0
                repeat(type.lengthBytes) { length = (length shl 8) or (data[offset++].toInt() and 0xFF) }
                if (offset + length > data.size) return null

                val value = try {
                    data.decodeToString(offset, offset + length, throwOnInvalidSequence = true)
                } catch (_: CharacterCodingException) {
                    return null
                }
                offset += length

                when (type) {
                    TLVType.MESSAGE_ID -> {
                        if (messageID != null) return null
                        messageID = value
                    }
                    TLVType.CONTENT, TLVType.EXTENDED_CONTENT -> {
                        if (content != null || length > MAX_EXTENDED_CONTENT_BYTES) return null
                        content = value
                    }
                }
            }

            return PrivateMessagePacket(
                messageID = messageID ?: return null,
                content = content ?: return null
            )
        }
    }

    override fun toString(): String {
        return "PrivateMessagePacket(messageID='$messageID', content='${content.take(50)}${if (content.length > 50) "..." else ""}')"
    }
}

/**
 * Read receipt data class for transport compatibility
 */
@Parcelize
data class ReadReceipt(
    val originalMessageID: String,
    val readerPeerID: String? = null
) : Parcelable
