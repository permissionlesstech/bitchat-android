package com.bitchat.android.mesh.engine

import com.bitchat.android.mesh.MeshTransport
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.service.TransportBridgeService

/** Puts packets on this engine's transport and hands them to the other transports. */
internal class MeshDispatcher(private val transport: MeshTransport) {

    /**
     * Sends [routed] to everyone, on every transport. False only when this transport did not take
     * the packet and does not [bridge unsent packets][MeshTransport.bridgesUnsentPackets].
     */
    fun broadcast(routed: RoutedPacket): Boolean {
        val accepted = transport.broadcastPacket(routed)
        if (!accepted && !transport.bridgesUnsentPackets) return false
        TransportBridgeService.broadcast(transport.id, routed)
        return true
    }

    /** Like [broadcast], but waits for the answer: whether any transport accepted the packet. */
    suspend fun broadcastAndReport(routed: RoutedPacket): Boolean {
        if (!transport.isEnabled) return false
        val accepted = transport.broadcastControlPacket(routed)
        val acceptedElsewhere = TransportBridgeService.broadcastAndReport(transport.id, routed)
        return accepted || acceptedElsewhere
    }

    /**
     * Sends [routed] on this transport only. Used for a directly linked peer's Noise ciphertext:
     * each transport has its own Noise sessions, so bridging would only flood the others with
     * packets that fail to decrypt.
     */
    fun broadcastOnThisTransport(routed: RoutedPacket): Boolean = transport.broadcastPacket(routed)

    fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean {
        val sent = transport.sendToPeer(peerID, routed)
        TransportBridgeService.sendToPeer(transport.id, peerID, routed.packet)
        return sent
    }

    fun sendToPeer(peerID: String, packet: BitchatPacket) {
        transport.sendPacketToPeer(peerID, packet)
        TransportBridgeService.sendToPeer(transport.id, peerID, packet)
    }

    suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) {
        transport.sendBulkToPeer(peerID, packet)
        TransportBridgeService.sendToPeer(transport.id, peerID, packet)
    }
}
