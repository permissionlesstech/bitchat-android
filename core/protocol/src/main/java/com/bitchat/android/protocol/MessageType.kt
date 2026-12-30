package com.bitchat.android.protocol

/**
 * Message types - exact same as iOS version with Noise Protocol support
 */
enum class MessageType(val value: UByte) {
    ANNOUNCE(0x01u),
    MESSAGE(0x02u),  // All user messages (private and broadcast)
    LEAVE(0x03u),
    NOISE_HANDSHAKE(0x10u),  // Noise handshake
    NOISE_ENCRYPTED(0x11u),  // Noise encrypted transport message
    FRAGMENT(0x20u), // Fragmentation for large packets
    REQUEST_SYNC(0x21u), // GCS-based sync request
    FILE_TRANSFER(0x22u), // New: File transfer packet (BLE voice notes, etc.)
    BOARD_POST(0x23u), // Signed notice or its deletion; carried by gossip sync until it expires
    GROUP_MESSAGE(0x25u), // Opaque private-group ciphertext broadcast
    NOSTR_CARRIER(0x28u), // Signed Nostr event ferried across mesh for gateway/bridge
    VOICE_FRAME(0x29u), // Ephemeral live push-to-talk frame; never added to gossip sync
    VIDEO_FRAME(0x2Du), // Ephemeral live video packet; never added to gossip sync
    CREW_BEACON(0x2Eu); // "Find my crew" beacon of someone unknown; never added to gossip sync

    companion object {
        fun fromValue(value: UByte): MessageType? = when (value) {
            0x01u.toUByte() -> ANNOUNCE
            0x02u.toUByte() -> MESSAGE
            0x03u.toUByte() -> LEAVE
            0x10u.toUByte() -> NOISE_HANDSHAKE
            0x11u.toUByte() -> NOISE_ENCRYPTED
            0x20u.toUByte() -> FRAGMENT
            0x21u.toUByte() -> REQUEST_SYNC
            0x22u.toUByte() -> FILE_TRANSFER
            0x23u.toUByte() -> BOARD_POST
            0x25u.toUByte() -> GROUP_MESSAGE
            0x28u.toUByte() -> NOSTR_CARRIER
            0x29u.toUByte() -> VOICE_FRAME
            0x2Du.toUByte() -> VIDEO_FRAME
            0x2Eu.toUByte() -> CREW_BEACON
            else -> null
        }
    }
}

/**
 * Special recipient IDs - exact same as iOS version
 */
object SpecialRecipients {
    val BROADCAST = ByteArray(8) { 0xFF.toByte() }  // All 0xFF = broadcast
}
