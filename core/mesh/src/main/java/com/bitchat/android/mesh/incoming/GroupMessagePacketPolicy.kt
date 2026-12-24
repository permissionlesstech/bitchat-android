package com.bitchat.android.mesh.incoming

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.SpecialRecipients

/**
 * Checks an opaque private-group packet before it is stored, relayed or delivered, as iOS does.
 *
 * The outer packet is unsigned and anyone can send one, so only well-formed, broadcast and recent
 * packets may reach the gossip store. Lives in the mesh package because relays without private
 * groups, such as Wear, enforce it too.
 */
object GroupMessagePacketPolicy {
    /** Same as iOS `TransportConfig.bleMaxTimestampSkewMs`. */
    const val MAX_FUTURE_SKEW_MS = 120_000L
    /** Same as the age limit in iOS `handleGroupMessage`. */
    const val MAX_AGE_MS = 6 * 60 * 60 * 1_000L

    private const val FIELD_GROUP_ID = 0x01
    private const val FIELD_EPOCH = 0x02
    private const val FIELD_NONCE = 0x03
    private const val FIELD_CIPHERTEXT = 0x04
    private const val FIELD_SILENT_TELEMETRY = 0x05
    private const val SILENT_TELEMETRY: Byte = 0x01
    private const val GROUP_ID_LENGTH = 16
    private const val EPOCH_LENGTH = 4
    private const val NONCE_LENGTH = 12
    private const val TAG_LENGTH = 16

    fun isAcceptable(packet: BitchatPacket, nowMs: Long): Boolean {
        val recipient = packet.recipientID
        if (recipient != null && !recipient.contentEquals(SpecialRecipients.BROADCAST)) return false
        if (packet.payload.isEmpty()) return false
        return isFresh(packet, nowMs) && hasEnvelopeShape(packet.payload)
    }

    fun isFresh(packet: BitchatPacket, nowMs: Long): Boolean {
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return false
        val timestampMs = packet.timestamp.toLong()
        return timestampMs <= nowMs + MAX_FUTURE_SKEW_MS && timestampMs >= nowMs - MAX_AGE_MS
    }

    /** Wall-clock time after which [packet] is no longer fresh. */
    fun expiresAtMs(packet: BitchatPacket): Long = packet.timestamp.toLong() + MAX_AGE_MS

    /** The cleartext framing of `GroupMessageEnvelope`, without decrypting anything. */
    fun hasEnvelopeShape(payload: ByteArray): Boolean {
        val lengths = HashMap<Int, Int>()
        var offset = 0
        while (offset < payload.size) {
            if (offset + 3 > payload.size) return false
            val type = payload[offset].toInt() and 0xff
            val length = ((payload[offset + 1].toInt() and 0xff) shl 8) or
                (payload[offset + 2].toInt() and 0xff)
            offset += 3
            if (offset + length > payload.size) return false
            lengths[type] = length
            offset += length
        }
        return lengths[FIELD_GROUP_ID] == GROUP_ID_LENGTH &&
            lengths[FIELD_EPOCH] == EPOCH_LENGTH &&
            lengths[FIELD_NONCE] == NONCE_LENGTH &&
            (lengths[FIELD_CIPHERTEXT] ?: 0) > TAG_LENGTH
    }

    /**
     * Whether [payload] is a Crew Mode silent-telemetry envelope (`0x05 = 0x01`).
     * Silent pins are ephemeral and must not be cached in the 6-hour gossip store.
     */
    fun isSilentTelemetry(payload: ByteArray): Boolean {
        if (payload.isEmpty()) return false
        var isSilent = false
        var offset = 0
        while (offset < payload.size) {
            if (offset + 3 > payload.size) return false
            val type = payload[offset].toInt() and 0xff
            val length = ((payload[offset + 1].toInt() and 0xff) shl 8) or
                (payload[offset + 2].toInt() and 0xff)
            offset += 3
            if (offset + length > payload.size) return false
            if (type == FIELD_SILENT_TELEMETRY) {
                isSilent = length == 1 && payload[offset] == SILENT_TELEMETRY
            }
            offset += length
        }
        return isSilent
    }
}
