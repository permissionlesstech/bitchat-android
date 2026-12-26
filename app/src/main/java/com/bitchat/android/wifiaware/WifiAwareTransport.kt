package com.bitchat.android.wifiaware

import android.net.ConnectivityManager
import android.util.Log
import com.bitchat.android.mesh.FragmentingPacketSender
import com.bitchat.android.mesh.MeshTransport
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.util.toHexString
import java.io.IOException
import java.net.Inet6Address
import java.net.Socket

/** Writes the packets of the mesh engine to the sockets of the connected Wi-Fi Aware peers. */
internal class WifiAwareTransport(
    private val myPeerID: String,
    private val cm: ConnectivityManager,
    private val connectionTracker: WifiAwareConnectionTracker,
    private val ingressLinks: WifiAwareIngressLinks,
    /** Needs the mesh engine, which in turn needs this transport. */
    private val fragmentingSender: () -> FragmentingPacketSender
) : MeshTransport {
    override val id: String = ID

    fun isDirectPeer(peerID: String): Boolean =
        connectionTracker.getSocketForPeer(peerID) != null

    /**
     * Broadcasts routed packet to currently connected peers.
     */
    override fun broadcastPacket(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        if (packet.senderID.toHexString() == myPeerID && !packet.route.isNullOrEmpty()) {
            val firstHop = packet.route!![0].toHexString()
            if (sendRoutedPacketToPeer(firstHop, routed)) {
                return true
            }
        }

        val recipientId = packet.recipientID?.toHexString()
        if (recipientId != null && !packet.recipientID.contentEquals(SpecialRecipients.BROADCAST)) {
            if (sendRoutedPacketToPeer(recipientId, routed)) {
                return true
            }
        }

        return fragmentingSender().send(routed, "Wi-Fi Aware broadcast") { single ->
            broadcastSinglePacket(single)
        }
    }

    /**
     * Send packet to connected peer.
     */
    override fun sendPacketToPeer(peerID: String, packet: BitchatPacket): Boolean {
        return sendRoutedPacketToPeer(peerID, RoutedPacket(packet))
    }

    private fun sendRoutedPacketToPeer(peerID: String, routed: RoutedPacket): Boolean {
        if (connectionTracker.getSocketForPeer(peerID) == null) {
            return false
        }
        return fragmentingSender().send(routed, "Wi-Fi Aware peer ${peerID.take(8)}") { single ->
            sendSinglePacketToPeer(peerID, single.packet)
        }
    }

    private fun broadcastSinglePacket(routed: RoutedPacket): Boolean {
        val data = routed.packet.toBinaryData() ?: return false
        return broadcastRaw(data)
    }

    /**
     * Broadcasts raw bytes to currently connected peer.
     */
    private fun broadcastRaw(bytes: ByteArray): Boolean {
        var accepted = false
        connectionTracker.peerSockets.forEach { (pid, sock) ->
            try {
                sock.write(bytes)
                accepted = true
            } catch (e: IOException) {
                Log.e(TAG, "TX: write failed to ${pid.take(8)}: ${e.message}")
            }
        }
        return accepted
    }

    private fun sendSinglePacketToPeer(peerID: String, packet: BitchatPacket): Boolean {
        val data = packet.toBinaryData() ?: return false
        val sock = connectionTracker.getSocketForPeer(peerID)
        if (sock == null) {
            Log.d(TAG, "TX: no socket for ${peerID.take(8)}")
            return false
        }
        try {
            sock.write(data)
            return true
        } catch (e: IOException) {
            Log.e(TAG, "TX: write to ${peerID.take(8)} failed: ${e.message}")
            return false
        }
    }

    override fun sendPacketToLink(
        relayAddress: String,
        ingressLinkID: String,
        packet: BitchatPacket
    ): Boolean {
        val link = ingressLinks.resolve(ingressLinkID, relayAddress) ?: return false
        val data = packet.toBinaryData() ?: return false
        return try {
            link.transport.write(data)
            true
        } catch (e: IOException) {
            Log.e(
                TAG,
                "TX: exact-link write to ${relayAddress.take(8)} failed: ${e.message}"
            )
            false
        }
    }

    override fun cancelTransfer(transferId: String): Boolean {
        return fragmentingSender().cancelTransfer(transferId)
    }

    override fun getDeviceAddressForPeer(peerID: String): String? {
        return connectionTracker.getSocketForPeer(peerID)?.let { resolveScopedAddress(it.rawSocket) }
    }

    override fun getDeviceAddressToPeerMapping(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        connectionTracker.peerSockets.forEach { (pid, sock) ->
            map[pid] = resolveScopedAddress(sock.rawSocket) ?: "unknown"
        }
        return map
    }

    /**
     * Helper to resolve a scoped IPv6 address from a socket for UI display.
     */
    private fun resolveScopedAddress(sock: Socket): String? {
        val addr = sock.inetAddress as? Inet6Address ?: return sock.inetAddress?.hostAddress
        if (addr.scopeId != 0 || addr.isLoopbackAddress) return addr.hostAddress

        // If address has no scope but we are on Aware (Link-Local fe80), attempt interface resolution
        val iface = try {
            val lp = cm.getLinkProperties(cm.activeNetwork)
            lp?.interfaceName ?: "aware0"
        } catch (_: Exception) { "aware0" }

        return "${addr.hostAddress}%$iface"
    }

    override fun getTransportDebugInfo(): String {
        return connectionTracker.getDebugInfo()
    }

    companion object {
        const val ID = "WIFI"
        private const val TAG = "WifiAwareTransport"
    }
}
