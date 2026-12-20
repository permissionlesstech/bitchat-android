package com.bitchat.android.services.meshgraph

import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.util.toHexString

/**
 * Shared target-filtering policy for broadcast relaying across BLE and Wi-Fi Aware.
 *
 * Guarantees two invariants:
 * 1. Echo/loopback suppression always skips the incoming transport link (`relayAddress` +
 *    generation-checked `ingressLinkID`, including any sibling link sharing a still-current BLE
 *    ACL), packet origin (`senderID`), and immediate previous hop (`previousHopPeerID`).
 * 2. When relaying a non-conservative broadcast packet, skips forwarding to any verified target
 *    peer that is a fresh, mutually confirmed 1-hop neighbor of either `senderID` (origin) or
 *    `previousHopPeerID`. Fails open (does not prune) whenever the packet is unicast/directed,
 *    conservative (including fragmented conservative payloads or undecodable fragment headers),
 *    locally originated, has an unidentified target link, or has an unknown, replaced, or expired
 *    previous hop.
 */
object BroadcastPruningPolicy {

    /**
     * Returns true if transmitting [routed] to the candidate link/peer should be skipped.
     *
     * @param ingressLinkStillCurrent True when the transport has verified that the exact incoming
     *   link generation (`routed.relayAddress` + `routed.ingressLinkID`) is still live (used on
     *   dual-role BLE so a live sibling client/server link sharing the same ACL is also treated as
     *   an echo even before `ANNOUNCE` observation, while a replacement link after disconnect is
     *   still allowed).
     */
    fun shouldSkipTarget(
        routed: RoutedPacket,
        myPeerID: String,
        targetPeerID: String?,
        targetAddress: String? = null,
        resolvedPreviousHopPeerID: String? = routed.previousHopPeerID,
        graphService: MeshGraphService = MeshGraphService.getInstance(),
        edgeMaxAgeMs: Long = MeshGraphService.DEFAULT_EDGE_MAX_AGE_MS,
        targetLinkID: String? = null,
        ingressLinkStillCurrent: Boolean = false
    ): Boolean {
        // 1. Never echo back onto the incoming link/ACL the packet arrived on.
        // When both ingress and target link generations are known, require matching linkID unless
        // the incoming link itself is still current at that address (dual-role BLE sibling link).
        // A late packet from a disconnected/replaced connection cannot suppress a new peer at the
        // same reusable address.
        val sameIncomingAddress =
            targetAddress != null && routed.relayAddress != null && targetAddress == routed.relayAddress
        val sameLinkGeneration =
            routed.ingressLinkID == null ||
                targetLinkID == null ||
                targetLinkID == routed.ingressLinkID ||
                ingressLinkStillCurrent
        if (sameIncomingAddress && sameLinkGeneration) {
            return true
        }

        val originPeerID = routed.packet.senderID.toHexString()

        // 2. Never send back to the packet's originator.
        if (targetPeerID != null && targetPeerID == originPeerID) {
            return true
        }

        // 3. Never echo back to the immediate previous hop (even across transports or sibling links).
        if (targetPeerID != null &&
            resolvedPreviousHopPeerID != null &&
            targetPeerID == resolvedPreviousHopPeerID
        ) {
            return true
        }

        // 4. Locally originated packets always fan out to all direct neighbors.
        if (originPeerID == myPeerID) {
            return false
        }

        // 5. Directed/unicast broadcast fallbacks and conservative/topology-healing packets
        // (including fragmented conservative packets) skip neighbor pruning so broken links heal
        // and private/control traffic is never delayed by stale gossip edges.
        if (routed.skipNeighborPruning ||
            !isBroadcastPacket(routed.packet) ||
            isConservativePacket(routed.packet)
        ) {
            return false
        }

        // 6. Unidentified target links are never pruned (fail-safe for newly connected/legacy peers).
        if (targetPeerID == null) {
            return false
        }

        // 7. Unknown, replaced, or expired previous hop disables neighbor pruning completely
        // (including origin neighbors) so late packets cannot prune the only live path.
        if (resolvedPreviousHopPeerID.isNullOrBlank() ||
            !graphService.isFreshAnnouncement(resolvedPreviousHopPeerID, edgeMaxAgeMs)
        ) {
            return false
        }

        // 8. Prune targets that are fresh confirmed neighbors of origin or previous hop.
        if (graphService.isFreshConfirmedNeighbor(originPeerID, targetPeerID, edgeMaxAgeMs)) {
            return true
        }
        if (resolvedPreviousHopPeerID != originPeerID &&
            graphService.isFreshConfirmedNeighbor(resolvedPreviousHopPeerID, targetPeerID, edgeMaxAgeMs)
        ) {
            return true
        }

        return false
    }

    private fun isBroadcastPacket(packet: BitchatPacket): Boolean {
        val recipientID = packet.recipientID ?: return true
        return recipientID.contentEquals(SpecialRecipients.BROADCAST)
    }

    private fun isConservativePacket(packet: BitchatPacket): Boolean {
        val outerType = MessageType.fromValue(packet.type)
        if (isConservativePacketType(outerType)) return true
        if (outerType == MessageType.FRAGMENT) {
            val originalType = FragmentPayload.decodeOriginalType(packet.payload) ?: return true
            return isConservativePacketType(MessageType.fromValue(originalType))
        }
        return false
    }

    private fun isConservativePacketType(messageType: MessageType?): Boolean {
        return when (messageType) {
            MessageType.ANNOUNCE,
            MessageType.LEAVE,
            MessageType.NOISE_HANDSHAKE,
            MessageType.NOISE_ENCRYPTED,
            MessageType.REQUEST_SYNC -> true
            else -> false
        }
    }
}
