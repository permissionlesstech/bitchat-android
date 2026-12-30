package com.bitchat.android.mesh

import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket

/**
 * Transport abstraction used by MeshCore to send packets via a specific medium.
 */
interface MeshTransport {
    val id: String

    /** False while the user has switched this transport off. */
    val isEnabled: Boolean get() = true

    /**
     * Whether a packet this transport did not take still goes to the other transports. When false
     * such a packet counts as not sent.
     */
    val bridgesUnsentPackets: Boolean get() = true

    /**
     * Broadcasts a packet and reports whether at least one concrete transport write was accepted.
     */
    fun broadcastPacket(routed: RoutedPacket): Boolean

    /** [broadcastPacket], waiting for the transport's answer where it is not immediate. */
    suspend fun broadcastControlPacket(routed: RoutedPacket): Boolean = broadcastPacket(routed)

    fun sendPacketToPeer(peerID: String, packet: BitchatPacket): Boolean

    /** [sendPacketToPeer] for a packet being relayed, with what is known about its origin. */
    fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean =
        sendPacketToPeer(peerID, routed.packet)

    /** [sendPacketToPeer] at a pace that leaves room for urgent traffic. */
    suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket): Boolean =
        sendPacketToPeer(peerID, packet)

    /**
     * Send through an exact transport generation rather than a reusable peer alias.
     * Transports that cannot prove the link identity must decline the operation.
     */
    fun sendPacketToLink(
        relayAddress: String,
        ingressLinkID: String,
        packet: BitchatPacket
    ): Boolean = false

    fun cancelTransfer(transferId: String): Boolean = false

    fun getDeviceAddressForPeer(peerID: String): String? = null

    fun getDeviceAddressToPeerMapping(): Map<String, String> = emptyMap()

    fun getTransportDebugInfo(): String = ""
}
