package com.bitchat.android.mesh.engine

import com.bitchat.android.mesh.MeshTransport
import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket

/**
 * Puts packets on this engine's transport and hands them to the other transports. Everything the
 * engine sends passes here, and nothing does once the engine [has ended][isTerminated]: what was
 * still queued then is dropped. A packet already on its way to the radio is not waited for.
 */
internal class MeshDispatcher(
    private val transport: MeshTransport,
    private val isTerminated: () -> Boolean
) {

    /**
     * Sends [routed] to everyone, on every transport. False only when the engine has ended, or when
     * this transport did not take the packet and does not
     * [bridge unsent packets][MeshTransport.bridgesUnsentPackets].
     */
    fun broadcast(routed: RoutedPacket): Boolean {
        if (isTerminated()) return false
        val accepted = transport.broadcastPacket(routed)
        if (isTerminated()) return accepted
        if (!accepted && !transport.bridgesUnsentPackets) return false
        TransportBridgeService.broadcast(transport.id, routed)
        return true
    }

    /** Like [broadcast], but waits for the answer: whether any transport accepted the packet. */
    suspend fun broadcastAndReport(routed: RoutedPacket): Boolean {
        if (isTerminated() || !transport.isEnabled) return false
        val accepted = transport.broadcastControlPacket(routed)
        if (isTerminated()) return accepted
        val acceptedElsewhere = TransportBridgeService.broadcastAndReport(transport.id, routed)
        return accepted || acceptedElsewhere
    }

    /**
     * Sends [routed] on this transport only. Used for packets the other transports already have, and
     * for a directly linked peer's Noise ciphertext: each transport has its own Noise sessions, so
     * bridging would only flood the others with packets that fail to decrypt.
     */
    fun broadcastOnThisTransport(routed: RoutedPacket): Boolean =
        !isTerminated() && transport.broadcastPacket(routed)

    fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean {
        if (isTerminated()) return false
        val sent = transport.sendToPeer(peerID, routed)
        if (!isTerminated()) TransportBridgeService.sendToPeer(transport.id, peerID, routed.packet)
        return sent
    }

    fun sendToPeer(peerID: String, packet: BitchatPacket) {
        if (isTerminated()) return
        transport.sendPacketToPeer(peerID, packet)
        if (!isTerminated()) TransportBridgeService.sendToPeer(transport.id, peerID, packet)
    }

    suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket) {
        if (isTerminated()) return
        transport.sendBulkToPeer(peerID, packet)
        if (!isTerminated()) TransportBridgeService.sendToPeer(transport.id, peerID, packet)
    }
}
