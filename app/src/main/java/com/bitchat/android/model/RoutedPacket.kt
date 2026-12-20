package com.bitchat.android.model

import com.bitchat.android.protocol.BitchatPacket

/**
 * Represents a routed packet with additional metadata
 * Used for processing and routing packets in the mesh network
 */
data class RoutedPacket(
    val packet: BitchatPacket,
    val peerID: String? = null,           // Who sent it (parsed from packet.senderID)
    val relayAddress: String? = null,     // Address it came from (for avoiding loopback)
    val transferId: String? = null,       // Optional stable transfer ID for progress tracking
    /** Exact fragments admitted during private-media prepare; never rebuild them at commit. */
    val preparedPackets: List<BitchatPacket>? = null,
    // Opaque, process-local ingress identity. Unlike relayAddress, this distinguishes replacement
    // sockets for the same provisional peer and must never be serialized onto the mesh.
    val ingressLinkID: String? = null,
    /**
     * Process-local verified peer ID of the immediate neighbor that handed us this packet.
     * Distinct from [peerID] (the packet's original senderID) on multi-hop relays; never serialized.
     */
    val previousHopPeerID: String? = null,
    /**
     * Process-local flag set on conservative fallbacks (such as failed source-route next hops)
     * so broadcasters skip neighbor pruning and flood to all eligible links. Never serialized.
     */
    val skipNeighborPruning: Boolean = false,
    /**
     * Process-local reference to the ingress link on the originating transport when this packet
     * was bridged across transports via TransportBridgeService. Never serialized.
     */
    val bridgedIngress: BridgedIngressOrigin? = null
) {
    data class BridgedIngressOrigin(
        val transportId: String,
        val relayAddress: String?,
        val ingressLinkID: String?
    )
}
