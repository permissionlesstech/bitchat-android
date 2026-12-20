package com.bitchat.android.wifiaware

import android.util.Log
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.services.meshgraph.BroadcastPruningPolicy
import com.bitchat.android.services.meshgraph.MeshGraphService
import java.io.IOException

/**
 * Broadcasts single Wi-Fi Aware packets to connected peer sockets with echo suppression and
 * fresh confirmed origin/previous-hop neighbor pruning via [BroadcastPruningPolicy].
 */
internal class WifiAwarePacketBroadcaster(
    private val myPeerID: String,
    private val connectionTracker: WifiAwareConnectionTracker,
    private val ingressLinks: Map<String, IngressLinkPolicy.Link<SyncedSocket>>,
    private val meshGraphProvider: () -> MeshGraphService = MeshGraphService::getInstance,
    private val edgeMaxAgeMs: Long = MeshGraphService.DEFAULT_EDGE_MAX_AGE_MS,
    private val isBridgedIngressCurrent: (RoutedPacket.BridgedIngressOrigin, String?) -> Boolean =
        TransportBridgeService::isBridgedIngressCurrent
) {
    companion object {
        private const val TAG = "WifiAwarePacketBroadcaster"
    }

    fun broadcastSinglePacket(routed: RoutedPacket): Boolean {
        val data = routed.packet.toBinaryData() ?: return false
        val graphService = meshGraphProvider()

        val resolvedLink = if (routed.bridgedIngress == null && routed.ingressLinkID != null) {
            IngressLinkPolicy.resolve(
                ingressLinkID = routed.ingressLinkID,
                relayAddress = routed.relayAddress,
                links = ingressLinks,
                currentTransportForRelay = connectionTracker::getSocketForPeer
            )
        } else {
            null
        }
        val ingressSocket = resolvedLink?.transport

        val resolvedPreviousHopPeerID = when {
            routed.bridgedIngress != null ->
                routed.previousHopPeerID?.takeIf { isBridgedIngressCurrent(routed.bridgedIngress, it) }
            routed.ingressLinkID != null ->
                resolvedLink?.let {
                    connectionTracker.verifiedCanonicalPeerIdIfSocketCurrent(
                        it.relayAddress,
                        it.transport
                    )
                }
            else -> routed.previousHopPeerID
        }

        var accepted = false
        for (entry in connectionTracker.snapshotPeerSockets()) {
            if (ingressSocket != null && entry.socket === ingressSocket) {
                continue
            }
            val verifiedTargetPeerId = entry.canonicalPeerId.takeIf { entry.isVerified }
            val targetLinkID = if (routed.ingressLinkID != null) {
                // Distinct from any UUID ingressLinkID so a replacement socket at the same
                // address is never suppressed as the stale incoming link.
                "socket:${System.identityHashCode(entry.socket)}"
            } else {
                null
            }
            if (BroadcastPruningPolicy.shouldSkipTarget(
                    routed = routed,
                    myPeerID = myPeerID,
                    targetPeerID = verifiedTargetPeerId,
                    targetAddress = entry.canonicalPeerId,
                    resolvedPreviousHopPeerID = resolvedPreviousHopPeerID,
                    graphService = graphService,
                    edgeMaxAgeMs = edgeMaxAgeMs,
                    targetLinkID = targetLinkID
                )
            ) {
                continue
            }
            try {
                entry.socket.write(data)
                accepted = true
            } catch (e: IOException) {
                Log.e(TAG, "TX: write failed to ${entry.canonicalPeerId.take(8)}: ${e.message}")
            }
        }
        return accepted
    }
}
