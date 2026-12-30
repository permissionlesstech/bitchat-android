package com.bitchat.android.mesh.engine

import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients

/** Builds the unsigned packets this peer originates. */
internal class MeshPacketFactory(
    private val myPeerID: String,
    private val maxTtl: UByte
) {
    fun broadcast(
        type: MessageType,
        payload: ByteArray,
        version: UByte = 1u,
        timestampMs: Long = System.currentTimeMillis(),
        ttl: UByte = maxTtl
    ): BitchatPacket =
        packet(type, SpecialRecipients.BROADCAST, payload, version, timestampMs, ttl)

    fun addressed(
        type: MessageType,
        recipientPeerID: String,
        payload: ByteArray,
        version: UByte = 1u,
        ttl: UByte = maxTtl
    ): BitchatPacket = packet(
        type,
        MeshPacketUtils.hexStringToByteArray(recipientPeerID),
        payload,
        version,
        System.currentTimeMillis(),
        ttl
    )

    /** ANNOUNCE and LEAVE carry no recipient at all. */
    fun unaddressed(type: MessageType, payload: ByteArray): BitchatPacket =
        BitchatPacket(type = type.value, ttl = maxTtl, senderID = myPeerID, payload = payload)

    private fun packet(
        type: MessageType,
        recipientID: ByteArray,
        payload: ByteArray,
        version: UByte,
        timestampMs: Long,
        ttl: UByte
    ) = BitchatPacket(
        version = version,
        type = type.value,
        senderID = MeshPacketUtils.hexStringToByteArray(myPeerID),
        recipientID = recipientID,
        timestamp = timestampMs.toULong(),
        payload = payload,
        signature = null,
        ttl = ttl
    )

    companion object {
        /** Version 2 has a 4-byte payload length; version 1 stops at 65,535 bytes. */
        fun versionFor(payload: ByteArray): UByte = if (payload.size > 0xffff) 2u else 1u
    }
}
