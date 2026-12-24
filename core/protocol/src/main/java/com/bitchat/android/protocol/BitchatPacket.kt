package com.bitchat.android.protocol

import android.os.Parcelable
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import com.bitchat.android.model.IdentityAnnouncement

/**
 * Payload as it arrived on the wire, set by [BinaryProtocol.decode].
 *
 * Signatures cover a re-encoding of the packet, and verification re-encodes too.
 * DEFLATE output is not canonical and clients use different encoders
 * (java.util.zip.Deflater here, Apple's compression_encode_buffer on iOS), so
 * re-compressing can change the preimage and reject a valid packet. Reusing these
 * bytes also stops a relay, which re-encodes on TTL decrement, from substituting
 * its own encoding.
 *
 * [forPayload] ties the bytes to the payload they decode to: replace the payload
 * and the encoder compresses instead.
 *
 * Not a data class: generated equals/hashCode over ByteArray compares references.
 */
class WirePayload(
    val bytes: ByteArray,
    val compressed: Boolean,
    val forPayload: ByteArray
)

/**
 * Binary packet format - 100% backward compatible with iOS version
 *
 * Header (14 bytes for v1, 16 bytes for v2):
 * - Version: 1 byte
 * - Type: 1 byte
 * - TTL: 1 byte
 * - Timestamp: 8 bytes (UInt64, big-endian)
 * - Flags: 1 byte (bit 0: hasRecipient, bit 1: hasSignature, bit 2: isCompressed, bit 3: hasRoute,
 *   bit 4: isSyncReply; sent for iOS, ignored when received)
 * - PayloadLength: 2 bytes (v1) / 4 bytes (v2) (big-endian)
 *
 * Variable sections:
 * - SenderID: 8 bytes (fixed)
 * - RecipientID: 8 bytes (if hasRecipient flag set)
 * - Payload: Variable length (includes original size if compressed)
 * - Signature: 64 bytes (if hasSignature flag set)
 */
@Parcelize
data class BitchatPacket(
    val version: UByte = 1u,
    val type: UByte,
    val senderID: ByteArray,
    val recipientID: ByteArray? = null,
    val timestamp: ULong,
    val payload: ByteArray,
    var signature: ByteArray? = null,  // Changed from val to var for packet signing
    var ttl: UByte,
    var route: List<ByteArray>? = null, // Optional source route: ordered list of peerIDs (8 bytes each), not including sender and final recipient
    // Set by BinaryProtocol.decode. Not part of packet identity, so it stays out of
    // the parcel, equals and hashCode. Losing it only costs a re-compression.
    @IgnoredOnParcel val wirePayload: WirePayload? = null,
    // Marks a packet sent in answer to a sync request. iOS drops packets with an old timestamp
    // unless they are marked. Says how this copy travels, not what it is, so it is not signed and
    // not part of packet identity.
    @IgnoredOnParcel val isSyncReply: Boolean = false
) : Parcelable {

    // Transient per-instance verification cache to avoid redundant Ed25519 verifications
    // when SecurityManager validates a packet and MessageHandler immediately consumes it.
    // Validated against exact field references so any copy() or mutation invalidates it.
    // Public only for :core:mesh. Nobody but SecurityManager may set it.
    @IgnoredOnParcel
    @Transient
    var cachedVerifiedAnnouncement: VerifiedAnnouncementCacheEntry? = null

    class VerifiedAnnouncementCacheEntry(
        val peerID: String,
        val payloadRef: ByteArray,
        val signatureRef: ByteArray?,
        val senderIDRef: ByteArray,
        val announcement: IdentityAnnouncement
    )

    constructor(
        type: UByte,
        ttl: UByte,
        senderID: String,
        payload: ByteArray
    ) : this(
        version = 1u,
        type = type,
        senderID = hexStringToByteArray(senderID),
        recipientID = null,
        timestamp = (System.currentTimeMillis()).toULong(),
        payload = payload,
        signature = null,
        ttl = ttl
    )

    fun toBinaryData(padding: Boolean = true): ByteArray? {
        return BinaryProtocol.encode(this, padding = padding)
    }

    /**
     * Create binary representation for signing (without signature and TTL fields)
     * TTL is excluded because it changes during packet relay operations
     */
    fun toBinaryDataForSigning(): ByteArray? {
        // Create a copy without signature and with fixed TTL for signing
        // TTL must be excluded because it changes during relay
        val unsignedPacket = BitchatPacket(
            version = version,
            type = type,
            senderID = senderID,
            recipientID = recipientID,
            timestamp = timestamp,
            payload = payload,
            signature = null, // Remove signature for signing
            route = route,
            ttl = com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS, // Use fixed TTL=0 for signing to ensure relay compatibility
            wirePayload = wirePayload // preimage must use the originator's bytes
        )
        return BinaryProtocol.encode(unsignedPacket)
    }

    companion object {
        fun fromBinaryData(data: ByteArray): BitchatPacket? {
            return BinaryProtocol.decode(data)
        }

        /**
         * Convert hex string peer ID to binary data (8 bytes) - exactly same as iOS
         */
        private fun hexStringToByteArray(hexString: String): ByteArray =
            com.bitchat.android.util.hexPeerIdToByteArray(hexString)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as BitchatPacket

        if (version != other.version) return false
        if (type != other.type) return false
        if (!senderID.contentEquals(other.senderID)) return false
        if (recipientID != null) {
            if (other.recipientID == null) return false
            if (!recipientID.contentEquals(other.recipientID)) return false
        } else if (other.recipientID != null) return false
        if (timestamp != other.timestamp) return false
        if (!payload.contentEquals(other.payload)) return false
        if (signature != null) {
            if (other.signature == null) return false
            if (!signature.contentEquals(other.signature)) return false
        } else if (other.signature != null) return false
        if (ttl != other.ttl) return false
        if (route != null || other.route != null) {
            val a = route?.map { it.toList() } ?: emptyList()
            val b = other.route?.map { it.toList() } ?: emptyList()
            if (a != b) return false
        }

        return true
    }

    override fun hashCode(): Int {
        var result = version.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + senderID.contentHashCode()
        result = 31 * result + (recipientID?.contentHashCode() ?: 0)
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + (signature?.contentHashCode() ?: 0)
        result = 31 * result + ttl.hashCode()
        result = 31 * result + (route?.fold(1) { acc, bytes -> 31 * acc + bytes.contentHashCode() } ?: 0)
        return result
    }
}
