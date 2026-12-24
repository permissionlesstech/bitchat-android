package com.bitchat.android.wifiaware

import android.util.Log
import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.mesh.peer.DirectLinkAnnouncementPolicy
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.toHexString

/** Reads packets from the sockets, and learns from announcements who is behind each of them. */
internal class WifiAwareIngress(
    private val maxTtl: UByte,
    private val state: WifiAwareServiceState,
    private val connectionTracker: WifiAwareConnectionTracker,
    private val directory: WifiAwarePeerDirectory,
    private val ingressLinks: WifiAwareIngressLinks,
    private val meshCore: MeshCore,
    private val peerCleanup: WifiAwarePeerCleanup,
    private val publishSnapshot: () -> Unit
) {
    /**
     * Listens for incoming packets from a connected peer and dispatches them through
     * the packet processor.
     *
     * @param socket Socket connected to the peer
     * @param initialLogicalPeerId Temporary identifier before peer ID resolution
     */
    fun listenToPeer(socket: SyncedSocket, initialLogicalPeerId: String) {
        val logicalPeerId = initialLogicalPeerId
        val ingressLinkID = ingressLinks.open(logicalPeerId, socket)
        while (state.isActive) {
            val raw = socket.read() ?: break

            if (raw.isEmpty()) {
                // Keep-alive (0 length frame)
                continue
            }

            val pkt = BitchatPacket.fromBinaryData(raw) ?: continue

            val senderPeerHex = pkt.senderID?.toHexString()?.take(16) ?: continue

            if (pkt.type == MessageType.ANNOUNCE.value && pkt.ttl >= maxTtl && senderPeerHex != logicalPeerId) {
                // Rebinding happens only after MeshCore validates and accepts this ANNOUNCE.
                Log.d(
                    TAG,
                    "RX: Wi-Fi peer observation ${logicalPeerId.take(8)} -> ${senderPeerHex.take(8)} pending ANNOUNCE validation"
                )
            }

            // Route the packet:
            // - peerID = Originator (who signed it)
            // - relayAddress = Neighbor (who sent it to us over this socket)
            meshCore.processIncoming(pkt, senderPeerHex, logicalPeerId, ingressLinkID)
        }

        ingressLinks.close(ingressLinkID)

        // Breaking out of the loop means the socket is dead or service is stopping.
        Log.i(TAG, "Disconnected from ${logicalPeerId.take(8)} (socket closed)")
        peerCleanup.handlePeerDisconnection(logicalPeerId, socket)
        socket.close()
    }

    /** Handles an ANNOUNCE that the mesh engine accepted. */
    fun onAnnounceProcessed(routed: RoutedPacket) {
        publishSnapshot()
        routed.peerID?.let { pid ->
            DirectLinkAnnouncementPolicy.observationFor(routed, maxTtl)
                ?.let(::observeDirectIngressLink)
            try {
                meshCore.gossipSyncManager.scheduleInitialSyncToPeer(pid, 1_000)
            } catch (_: Exception) { }
        }
    }

    /**
     * Records a validated, non-relayed ANNOUNCE as a direct route. The exact-link check keeps stale
     * socket readers from rebinding a replacement connection, but Noise remains peer-scoped and is
     * not restarted or coupled to this routing observation.
     */
    private fun observeDirectIngressLink(
        observation: DirectLinkAnnouncementPolicy.Observation
    ) {
        val link = ingressLinks.resolve(observation.ingressLinkID, observation.relayAddress) ?: run {
            Log.d(
                TAG,
                "Ignoring direct ANNOUNCE for ${observation.peerID.take(8)}: ingress link is stale"
            )
            return
        }

        val provisionalPeerId = link.relayAddress
        val existingCanonical = connectionTracker.canonicalPeerId(provisionalPeerId)
        if (existingCanonical == observation.peerID) {
            try { meshCore.setDirectConnection(observation.peerID, true) } catch (_: Exception) { }
            return
        }
        if (existingCanonical != provisionalPeerId) {
            Log.w(
                TAG,
                "Refusing Wi-Fi route change ${existingCanonical.take(8)} -> ${observation.peerID.take(8)} on existing alias"
            )
            return
        }

        if (!connectionTracker.rebindPeerIdIfCurrent(
                provisionalPeerId,
                observation.peerID,
                link.transport
            )
        ) {
            Log.d(
                TAG,
                "Ignoring direct ANNOUNCE for ${observation.peerID.take(8)}: provisional socket changed"
            )
            return
        }
        directory.rebind(provisionalPeerId, observation.peerID)

        try { meshCore.setDirectConnection(provisionalPeerId, false) } catch (_: Exception) { }
        try { meshCore.removePeer(provisionalPeerId) } catch (_: Exception) { }
        try {
            meshCore.addOrUpdatePeer(
                observation.peerID,
                meshCore.getPeerNickname(observation.peerID) ?: observation.peerID
            )
        } catch (_: Exception) { }
        try { meshCore.setDirectConnection(observation.peerID, true) } catch (_: Exception) { }
        try {
            meshCore.gossipSyncManager.scheduleInitialSyncToPeer(observation.peerID, 1_000)
        } catch (_: Exception) { }
        publishSnapshot()

        Log.i(
            TAG,
            "Observed direct Wi-Fi route ${provisionalPeerId.take(8)} -> ${observation.peerID.take(8)}"
        )
    }

    private companion object {
        const val TAG = "WifiAwareIngress"
    }
}
