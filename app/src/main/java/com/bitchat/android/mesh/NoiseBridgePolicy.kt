package com.bitchat.android.mesh

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.util.toHexString

/**
 * Isolates per-transport Noise sessions across local transports bridged via
 * [com.bitchat.android.service.TransportBridgeService].
 *
 * Each local transport (such as BLE and Wi-Fi Aware) owns its own NoiseSessionManager while
 * sharing the same local peer ID. Forwarding a locally originated NOISE_HANDSHAKE or
 * NOISE_ENCRYPTED packet onto another local transport that is directly connected to the recipient
 * delivers frames encrypted or initiated under one NoiseSessionManager into the peer's other
 * NoiseSessionManager, causing decrypt failures and conflicting handshakes. Third-party relayed
 * packets (senderID != localPeerID) continue to bridge normally so multi-hop mixed-transport
 * meshes keep working.
 */
internal object NoiseBridgePolicy {
    fun shouldDropBridgedLocalNoisePacket(
        packet: BitchatPacket,
        localPeerID: String,
        isDirectRecipient: (String) -> Boolean
    ): Boolean {
        val type = MessageType.fromValue(packet.type)
        if (type != MessageType.NOISE_HANDSHAKE && type != MessageType.NOISE_ENCRYPTED) {
            return false
        }
        val senderID = packet.senderID.toHexString()
        if (senderID != localPeerID) return false
        val recipientBytes = packet.recipientID ?: return false
        if (recipientBytes.contentEquals(SpecialRecipients.BROADCAST)) return false
        val recipientID = recipientBytes.toHexString()
        return isDirectRecipient(recipientID)
    }
}
