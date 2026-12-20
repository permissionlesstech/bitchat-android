package com.bitchat.android.services.meshgraph

import com.bitchat.android.model.FragmentPayload
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BroadcastPruningPolicyTest {

    private var nowMs: Long = 10_000L
    private lateinit var graph: MeshGraphService

    private val localPeer = "1111111111111111"
    private val originPeer = "2222222222222222"
    private val prevHopPeer = "3333333333333333"
    private val targetPeer = "4444444444444444"

    @Before
    fun setUp() {
        nowMs = 10_000L
        MeshGraphService.resetForTesting { nowMs }
        graph = MeshGraphService.getInstance()
    }

    private fun packet(
        type: MessageType = MessageType.MESSAGE,
        sender: String = originPeer,
        recipient: ByteArray? = SpecialRecipients.BROADCAST,
        payload: ByteArray = "hello".toByteArray()
    ): BitchatPacket = BitchatPacket(
        type = type.value,
        senderID = hexToBytes(sender),
        recipientID = recipient,
        timestamp = 1_000UL,
        payload = payload,
        ttl = 5u
    )

    private fun fragmentPayload(originalType: MessageType): ByteArray =
        FragmentPayload(
            fragmentID = ByteArray(FragmentPayload.FRAGMENT_ID_SIZE) { 0x42 },
            index = 0,
            total = 2,
            originalType = originalType.value,
            data = "chunk".toByteArray()
        ).encode()

    private fun confirmEdge(a: String, b: String, ts: ULong = 100UL) {
        graph.updateFromAnnouncement(a, null, listOf(b), ts)
        graph.updateFromAnnouncement(b, null, listOf(a), ts)
    }

    @Test
    fun `prunes fresh mutually confirmed neighbor of origin`() {
        graph.updateFromAnnouncement(prevHopPeer, null, listOf(localPeer), 100UL)
        confirmEdge(originPeer, targetPeer)

        val routed = RoutedPacket(
            packet = packet(MessageType.MESSAGE),
            peerID = originPeer,
            relayAddress = "AA:BB:CC:DD:EE:01",
            ingressLinkID = "link-1",
            previousHopPeerID = prevHopPeer
        )

        assertTrue(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                targetAddress = "AA:BB:CC:DD:EE:02",
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph,
                targetLinkID = "link-2"
            )
        )
    }

    @Test
    fun `prunes fresh mutually confirmed neighbor of previous hop`() {
        confirmEdge(prevHopPeer, targetPeer)

        val routed = RoutedPacket(
            packet = packet(
                type = MessageType.FRAGMENT,
                payload = fragmentPayload(MessageType.FILE_TRANSFER)
            ),
            peerID = originPeer,
            previousHopPeerID = prevHopPeer
        )

        assertTrue(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )
    }

    @Test
    fun `never prunes fragmented conservative packets or truncated fragment headers`() {
        confirmEdge(originPeer, targetPeer)
        confirmEdge(prevHopPeer, targetPeer)

        val conservativeInnerTypes = listOf(
            MessageType.NOISE_ENCRYPTED,
            MessageType.ANNOUNCE,
            MessageType.NOISE_HANDSHAKE,
            MessageType.LEAVE,
            MessageType.REQUEST_SYNC
        )
        for (innerType in conservativeInnerTypes) {
            val routed = RoutedPacket(
                packet = packet(
                    type = MessageType.FRAGMENT,
                    payload = fragmentPayload(innerType)
                ),
                peerID = originPeer,
                previousHopPeerID = prevHopPeer
            )
            assertFalse(
                "Fragmented $innerType must stay conservative and never be neighbor-pruned",
                BroadcastPruningPolicy.shouldSkipTarget(
                    routed = routed,
                    myPeerID = localPeer,
                    targetPeerID = targetPeer,
                    resolvedPreviousHopPeerID = prevHopPeer,
                    graphService = graph
                )
            )
        }

        // Truncated/undecodable fragment header must fail open (never prune)
        val truncatedRouted = RoutedPacket(
            packet = packet(
                type = MessageType.FRAGMENT,
                payload = ByteArray(FragmentPayload.HEADER_SIZE - 1)
            ),
            peerID = originPeer,
            previousHopPeerID = prevHopPeer
        )
        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = truncatedRouted,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )
    }

    @Test
    fun `never prunes unicast packets falling back to broadcast while keeping echo suppression`() {
        confirmEdge(originPeer, targetPeer)
        confirmEdge(prevHopPeer, targetPeer)

        val unicastRecipient = hexToBytes("5555555555555555")
        val unicastRouted = RoutedPacket(
            packet = packet(
                type = MessageType.FILE_TRANSFER,
                recipient = unicastRecipient
            ),
            peerID = originPeer,
            relayAddress = "AA:BB:CC:DD:EE:01",
            ingressLinkID = "link-1",
            previousHopPeerID = prevHopPeer
        )

        // Neighbor pruning is skipped for directed/unicast fallback packets
        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = unicastRouted,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                targetAddress = "AA:BB:CC:DD:EE:02",
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph,
                targetLinkID = "link-2"
            )
        )

        // Echo suppression back to previous hop still applies
        assertTrue(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = unicastRouted,
                myPeerID = localPeer,
                targetPeerID = prevHopPeer,
                targetAddress = "AA:BB:CC:DD:EE:03",
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph,
                targetLinkID = "link-3"
            )
        )
    }

    @Test
    fun `does not prune unconfirmed one-sided edge`() {
        graph.updateFromAnnouncement(prevHopPeer, null, listOf(targetPeer), 100UL)
        // targetPeer omits TLV 0x04 / never declared prevHopPeer (legacy peer)
        graph.updateFromAnnouncement(targetPeer, null, null, 100UL)

        val routed = RoutedPacket(
            packet = packet(MessageType.MESSAGE),
            peerID = originPeer,
            previousHopPeerID = prevHopPeer
        )

        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )
    }

    @Test
    fun `disables all neighbor pruning when previous hop is null or expired`() {
        confirmEdge(originPeer, targetPeer)
        graph.updateFromAnnouncement(prevHopPeer, null, listOf(localPeer), 100UL)

        val routed = RoutedPacket(
            packet = packet(MessageType.MESSAGE),
            peerID = originPeer,
            previousHopPeerID = prevHopPeer
        )

        // Replaced / unknown previous hop disables origin-neighbor pruning too
        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                resolvedPreviousHopPeerID = null,
                graphService = graph
            )
        )

        // Advance past prevHopPeer freshness while refreshing origin/target edges
        nowMs += MeshGraphService.DEFAULT_EDGE_MAX_AGE_MS + 1L
        confirmEdge(originPeer, targetPeer, ts = 200UL)

        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )
    }

    @Test
    fun `never prunes conservative packet types or skipNeighborPruning fallbacks`() {
        confirmEdge(originPeer, targetPeer)
        confirmEdge(prevHopPeer, targetPeer)

        val conservativeTypes = listOf(
            MessageType.ANNOUNCE,
            MessageType.LEAVE,
            MessageType.NOISE_HANDSHAKE,
            MessageType.NOISE_ENCRYPTED,
            MessageType.REQUEST_SYNC
        )
        for (type in conservativeTypes) {
            val routed = RoutedPacket(
                packet = packet(type),
                peerID = originPeer,
                previousHopPeerID = prevHopPeer
            )
            assertFalse(
                "Conservative type $type must never be neighbor-pruned",
                BroadcastPruningPolicy.shouldSkipTarget(
                    routed = routed,
                    myPeerID = localPeer,
                    targetPeerID = targetPeer,
                    resolvedPreviousHopPeerID = prevHopPeer,
                    graphService = graph
                )
            )
        }

        val fallbackRouted = RoutedPacket(
            packet = packet(MessageType.MESSAGE),
            peerID = originPeer,
            previousHopPeerID = prevHopPeer,
            skipNeighborPruning = true
        )
        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = fallbackRouted,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )
    }

    @Test
    fun `never prunes locally originated packets or unidentified targets`() {
        confirmEdge(localPeer, targetPeer)
        confirmEdge(prevHopPeer, targetPeer)

        val localRouted = RoutedPacket(
            packet = packet(MessageType.MESSAGE, sender = localPeer),
            peerID = localPeer,
            previousHopPeerID = prevHopPeer
        )
        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = localRouted,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )

        val relayToUnknownTarget = RoutedPacket(
            packet = packet(MessageType.MESSAGE),
            peerID = originPeer,
            previousHopPeerID = prevHopPeer
        )
        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = relayToUnknownTarget,
                myPeerID = localPeer,
                targetPeerID = null,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )
    }

    @Test
    fun `echo suppression respects link generation and skips origin and previous hop`() {
        val routed = RoutedPacket(
            packet = packet(MessageType.ANNOUNCE),
            peerID = originPeer,
            relayAddress = "AA:BB:CC:DD:EE:01",
            ingressLinkID = "gen-1",
            previousHopPeerID = prevHopPeer
        )

        // Exact incoming link generation is skipped
        assertTrue(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                targetAddress = "AA:BB:CC:DD:EE:01",
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph,
                targetLinkID = "gen-1"
            )
        )

        // Replacement link at the same reusable address is NOT skipped when ingress link is gone
        assertFalse(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = targetPeer,
                targetAddress = "AA:BB:CC:DD:EE:01",
                resolvedPreviousHopPeerID = null,
                graphService = graph,
                targetLinkID = "gen-2",
                ingressLinkStillCurrent = false
            )
        )

        // Live sibling link sharing the same active BLE ACL IS skipped for echo suppression
        assertTrue(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = null,
                targetAddress = "AA:BB:CC:DD:EE:01",
                resolvedPreviousHopPeerID = null,
                graphService = graph,
                targetLinkID = "client-sibling",
                ingressLinkStillCurrent = true
            )
        )

        // Origin and previous hop are always skipped even on conservative packet types
        assertTrue(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = originPeer,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )
        assertTrue(
            BroadcastPruningPolicy.shouldSkipTarget(
                routed = routed,
                myPeerID = localPeer,
                targetPeerID = prevHopPeer,
                resolvedPreviousHopPeerID = prevHopPeer,
                graphService = graph
            )
        )
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 8) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
