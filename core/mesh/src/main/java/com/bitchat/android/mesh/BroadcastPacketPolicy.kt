package com.bitchat.android.mesh

import com.bitchat.android.mesh.incoming.GroupMessagePacketPolicy
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients

/**
 * Shared freshness policy for public broadcast packets across ingress, relay, and gossip sync.
 *
 * Matches iOS retention windows:
 * - Broadcast MESSAGE and GROUP_MESSAGE: 6 hours old, up to 2 minutes future skew.
 * - Broadcast FRAGMENT and FILE_TRANSFER: 15 minutes old, up to 2 minutes future skew.
 */
object BroadcastPacketPolicy {
    const val PUBLIC_MESSAGE_MAX_AGE_MS: Long = 6 * 60 * 60 * 1000L // 6 hours
    const val SHORT_PACKET_MAX_AGE_MS: Long = 15 * 60 * 1000L       // 15 minutes
    const val PUBLIC_PACKET_FUTURE_SKEW_MS: Long = 2 * 60 * 1000L   // 2 minutes

    fun isBroadcast(packet: BitchatPacket): Boolean =
        packet.recipientID == null || packet.recipientID.contentEquals(SpecialRecipients.BROADCAST)

    fun maxAgeMs(type: MessageType): Long? = when (type) {
        MessageType.MESSAGE -> PUBLIC_MESSAGE_MAX_AGE_MS
        MessageType.GROUP_MESSAGE -> GroupMessagePacketPolicy.MAX_AGE_MS
        MessageType.FRAGMENT, MessageType.FILE_TRANSFER -> SHORT_PACKET_MAX_AGE_MS
        else -> null
    }

    /**
     * Returns true when [packet] is within the allowed broadcast freshness window (or is not a
     * broadcast packet subject to broadcast age bounds).
     */
    fun isFreshBroadcast(packet: BitchatPacket, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isBroadcast(packet)) return true
        val type = MessageType.fromValue(packet.type) ?: return true
        val maxAge = maxAgeMs(type) ?: return true
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return false
        val ts = packet.timestamp.toLong()
        return ts <= nowMs + PUBLIC_PACKET_FUTURE_SKEW_MS && ts >= nowMs - maxAge
    }

    fun expiresAtMs(packet: BitchatPacket): Long? {
        val type = MessageType.fromValue(packet.type) ?: return null
        val maxAge = maxAgeMs(type) ?: return null
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return null
        val ts = packet.timestamp.toLong()
        return if (ts > Long.MAX_VALUE - maxAge) Long.MAX_VALUE else ts + maxAge
    }
}
