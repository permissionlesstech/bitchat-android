package com.bitchat.android.wifiaware

import android.net.ConnectivityManager
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.services.meshgraph.MeshGraphService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Socket

class WifiAwarePacketBroadcasterTest {

    private var nowMs: Long = 30_000L
    private lateinit var graph: MeshGraphService

    private val localPeer = "1111111111111111"
    private val originPeer = "2222222222222222"
    private val prevHopPeer = "3333333333333333"
    private val prunedNeighborPeer = "4444444444444444"
    private val unprunedPeer = "5555555555555555"

    @Before
    fun setUp() {
        nowMs = 30_000L
        MeshGraphService.resetForTesting { nowMs }
        graph = MeshGraphService.getInstance()
    }

    private fun confirmEdge(a: String, b: String, ts: ULong = 100UL) {
        graph.updateFromAnnouncement(a, null, listOf(b), ts)
        graph.updateFromAnnouncement(b, null, listOf(a), ts)
    }

    private fun socketWithSink(): Pair<SyncedSocket, ByteArrayOutputStream> {
        val out = ByteArrayOutputStream()
        val raw = mock<Socket> {
            on { getInputStream() } doReturn ByteArrayInputStream(byteArrayOf())
            on { getOutputStream() } doReturn out
        }
        return SyncedSocket(raw) to out
    }

    private fun messagePacket(
        type: MessageType = MessageType.MESSAGE,
        sender: String = originPeer
    ): BitchatPacket = BitchatPacket(
        type = type.value,
        senderID = hexToBytes(sender),
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = 1_000UL,
        payload = "wifi-hello".toByteArray(),
        ttl = 5u
    )

    @Test
    fun `prunes verified confirmed neighbor while keeping unverified provisional sockets`() {
        confirmEdge(prevHopPeer, prunedNeighborPeer)

        val tracker = WifiAwareConnectionTracker(
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            mock<ConnectivityManager>()
        )
        val (prevSock, prevOut) = socketWithSink()
        val (prunedSock, prunedOut) = socketWithSink()
        val (keptSock, keptOut) = socketWithSink()
        val (provisionalSock, provisionalOut) = socketWithSink()

        tracker.onClientConnected(prevHopPeer, prevSock)
        assertTrue(tracker.markSocketVerified(prevHopPeer, prevSock))

        tracker.onClientConnected(prunedNeighborPeer, prunedSock)
        assertTrue(tracker.markSocketVerified(prunedNeighborPeer, prunedSock))

        tracker.onClientConnected(unprunedPeer, keptSock)
        assertTrue(tracker.markSocketVerified(unprunedPeer, keptSock))

        // Connected under a provisional ID matching prunedNeighborPeer? Even if a socket has
        // not been cryptographically verified, it must never be pruned.
        val provisionalId = "6666666666666666"
        confirmEdge(prevHopPeer, provisionalId)
        tracker.onClientConnected(provisionalId, provisionalSock)

        val ingressLinks = mapOf(
            "wifi-link-1" to IngressLinkPolicy.Link(prevHopPeer, prevSock)
        )
        val broadcaster = WifiAwarePacketBroadcaster(
            myPeerID = localPeer,
            connectionTracker = tracker,
            ingressLinks = ingressLinks,
            meshGraphProvider = { graph }
        )

        val routed = RoutedPacket(
            packet = messagePacket(),
            peerID = originPeer,
            relayAddress = prevHopPeer,
            ingressLinkID = "wifi-link-1",
            previousHopPeerID = prevHopPeer
        )

        assertTrue(broadcaster.broadcastSinglePacket(routed))
        assertEquals("Incoming socket must not be echoed", 0, prevOut.size())
        assertEquals("Verified confirmed neighbor must be pruned", 0, prunedOut.size())
        assertTrue("Non-neighbor peer must receive relay", keptOut.size() > 0)
        assertTrue("Unverified provisional socket must never be pruned", provisionalOut.size() > 0)
    }

    @Test
    fun `replaced ingress socket fails open and disables origin and previous-hop pruning`() {
        confirmEdge(originPeer, prunedNeighborPeer)
        confirmEdge(prevHopPeer, prunedNeighborPeer)

        val tracker = WifiAwareConnectionTracker(
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            mock<ConnectivityManager>()
        )
        val (staleSock, _) = socketWithSink()
        val (replacementSock, replacementOut) = socketWithSink()
        val (neighborSock, neighborOut) = socketWithSink()

        tracker.onClientConnected(prevHopPeer, staleSock)
        assertTrue(tracker.markSocketVerified(prevHopPeer, staleSock))
        // Socket replaced before broadcaster runs
        tracker.onClientConnected(prevHopPeer, replacementSock)
        assertTrue(tracker.markSocketVerified(prevHopPeer, replacementSock))

        tracker.onClientConnected(prunedNeighborPeer, neighborSock)
        assertTrue(tracker.markSocketVerified(prunedNeighborPeer, neighborSock))

        val ingressLinks = mapOf(
            "wifi-link-stale" to IngressLinkPolicy.Link(prevHopPeer, staleSock)
        )
        val broadcaster = WifiAwarePacketBroadcaster(
            myPeerID = localPeer,
            connectionTracker = tracker,
            ingressLinks = ingressLinks,
            meshGraphProvider = { graph }
        )

        val routed = RoutedPacket(
            packet = messagePacket(),
            peerID = originPeer,
            relayAddress = prevHopPeer,
            ingressLinkID = "wifi-link-stale",
            previousHopPeerID = prevHopPeer
        )

        assertTrue(broadcaster.broadcastSinglePacket(routed))
        assertTrue("Replacement socket must not be skipped", replacementOut.size() > 0)
        assertTrue("Neighbor pruning must fail open when ingress socket was replaced", neighborOut.size() > 0)
    }

    @Test
    fun `bridged BLE packet prunes only while bridged ingress link stays live`() {
        confirmEdge(prevHopPeer, prunedNeighborPeer)

        val tracker = WifiAwareConnectionTracker(
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            mock<ConnectivityManager>()
        )
        val (neighborSock, neighborOut) = socketWithSink()
        val (keptSock, keptOut) = socketWithSink()
        tracker.onClientConnected(prunedNeighborPeer, neighborSock)
        assertTrue(tracker.markSocketVerified(prunedNeighborPeer, neighborSock))
        tracker.onClientConnected(unprunedPeer, keptSock)
        assertTrue(tracker.markSocketVerified(unprunedPeer, keptSock))

        var currentBridgedPeer: String? = prevHopPeer
        val broadcaster = WifiAwarePacketBroadcaster(
            myPeerID = localPeer,
            connectionTracker = tracker,
            ingressLinks = emptyMap(),
            meshGraphProvider = { graph },
            isBridgedIngressCurrent = { _, expectedPeer ->
                expectedPeer != null && expectedPeer == currentBridgedPeer
            }
        )

        val routed = RoutedPacket(
            packet = messagePacket(),
            peerID = originPeer,
            previousHopPeerID = prevHopPeer,
            bridgedIngress = RoutedPacket.BridgedIngressOrigin("BLE", "AA:BB:CC:DD:EE:01", "ble-link-1")
        )

        assertTrue(broadcaster.broadcastSinglePacket(routed))
        assertEquals(0, neighborOut.size())
        assertTrue(keptOut.size() > 0)

        currentBridgedPeer = unprunedPeer
        assertTrue(broadcaster.broadcastSinglePacket(routed))
        assertTrue("Stale or rebound bridged ingress must fail open and forward to neighbor", neighborOut.size() > 0)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 8) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
