package com.bitchat.android.mesh

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import com.bitchat.android.mesh.BluetoothConnectionTracker.ConnectionRole
import com.bitchat.android.mesh.BluetoothConnectionTracker.DeviceConnection
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.services.meshgraph.MeshGraphService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothPacketBroadcasterPruningTest {

    private var nowMs: Long = 20_000L
    private lateinit var graph: MeshGraphService

    private val localPeer = "1111111111111111"
    private val originPeer = "2222222222222222"
    private val prevHopPeer = "3333333333333333"
    private val prunedNeighborPeer = "4444444444444444"
    private val unprunedPeer = "5555555555555555"

    @Before
    fun setUp() {
        nowMs = 20_000L
        MeshGraphService.resetForTesting { nowMs }
        graph = MeshGraphService.getInstance()
    }

    private fun confirmEdge(a: String, b: String, ts: ULong = 100UL) {
        graph.updateFromAnnouncement(a, null, listOf(b), ts)
        graph.updateFromAnnouncement(b, null, listOf(a), ts)
    }

    @Suppress("DEPRECATION")
    private fun mockClientLink(
        tracker: BluetoothConnectionTracker,
        address: String,
        linkID: String,
        observedPeerID: String?
    ): AtomicInteger {
        val device = mock<BluetoothDevice>()
        whenever(device.address).thenReturn(address)
        val characteristic = mock<BluetoothGattCharacteristic>()
        val gatt = mock<BluetoothGatt>()
        val writes = AtomicInteger(0)
        whenever(gatt.writeCharacteristic(any())).thenAnswer {
            writes.incrementAndGet()
            true
        }
        tracker.addDeviceConnection(
            address,
            DeviceConnection(
                device = device,
                gatt = gatt,
                characteristic = characteristic,
                role = ConnectionRole.CLIENT,
                linkID = linkID
            )
        )
        if (observedPeerID != null) {
            assertTrue(tracker.observePeerIfCurrent(address, linkID, observedPeerID))
        }
        return writes
    }

    @Suppress("DEPRECATION")
    private fun mockServerLink(
        tracker: BluetoothConnectionTracker,
        address: String,
        linkID: String,
        observedPeerID: String?,
        gattServer: BluetoothGattServer,
        serverChar: BluetoothGattCharacteristic
    ): AtomicInteger {
        val device = mock<BluetoothDevice>()
        whenever(device.address).thenReturn(address)
        val notifies = AtomicInteger(0)
        whenever(gattServer.notifyCharacteristicChanged(eq(device), eq(serverChar), eq(false)))
            .thenAnswer {
                notifies.incrementAndGet()
                true
            }
        tracker.addDeviceConnection(
            address,
            DeviceConnection(
                device = device,
                role = ConnectionRole.SERVER,
                linkID = linkID
            )
        )
        assertTrue(tracker.setServerSubscribedIfCurrent(address, linkID, subscribed = true))
        if (observedPeerID != null) {
            assertTrue(tracker.observePeerIfCurrent(address, linkID, observedPeerID))
        }
        return notifies
    }

    private fun broadcastPacket(
        type: MessageType = MessageType.MESSAGE,
        sender: String = originPeer
    ): BitchatPacket = BitchatPacket(
        type = type.value,
        senderID = hexToBytes(sender),
        recipientID = SpecialRecipients.BROADCAST,
        timestamp = 1_000UL,
        payload = "payload".toByteArray(),
        ttl = 5u
    )

    @Test
    fun `prunes fresh confirmed neighbor of previous hop and keeps unpruned and unidentified targets`() {
        confirmEdge(prevHopPeer, prunedNeighborPeer)

        val scope = TestScope(StandardTestDispatcher())
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = localPeer,
            meshGraphProvider = { graph }
        )

        try {
            val prevWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:01", "prev-link", prevHopPeer)
            val prunedWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:02", "pruned-link", prunedNeighborPeer)
            val keptWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:03", "kept-link", unprunedPeer)
            val unknownWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:04", "unknown-link", observedPeerID = null)

            val routed = RoutedPacket(
                packet = broadcastPacket(MessageType.MESSAGE),
                peerID = originPeer,
                relayAddress = "AA:BB:CC:DD:EE:01",
                ingressLinkID = "prev-link",
                previousHopPeerID = prevHopPeer
            )

            runBlocking {
                assertTrue(broadcaster.broadcastControlPacketAndAwaitAcceptance(routed, null, null))
            }

            assertEquals("Incoming/previous-hop link must not be echoed", 0, prevWrites.get())
            assertEquals("Confirmed neighbor of previous hop must be pruned", 0, prunedWrites.get())
            assertEquals("Non-neighbor peer must receive relay", 1, keptWrites.get())
            assertEquals("Unidentified link must never be pruned", 1, unknownWrites.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Test
    fun `replaced ingress link fails open and disables neighbor pruning`() {
        confirmEdge(originPeer, prunedNeighborPeer)
        confirmEdge(prevHopPeer, prunedNeighborPeer)

        val scope = TestScope(StandardTestDispatcher())
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = localPeer,
            meshGraphProvider = { graph }
        )

        try {
            // Link gen-1 received the packet, then gen-2 replaced it at the same address before egress
            mockClientLink(tracker, "AA:BB:CC:DD:EE:01", "gen-1", prevHopPeer)
            val replacementWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:01", "gen-2", unprunedPeer)
            val neighborWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:02", "neighbor-link", prunedNeighborPeer)

            val routed = RoutedPacket(
                packet = broadcastPacket(MessageType.MESSAGE),
                peerID = originPeer,
                relayAddress = "AA:BB:CC:DD:EE:01",
                ingressLinkID = "gen-1",
                previousHopPeerID = prevHopPeer
            )

            runBlocking {
                assertTrue(broadcaster.broadcastControlPacketAndAwaitAcceptance(routed, null, null))
            }

            assertEquals("Replacement link at same address must not be suppressed", 1, replacementWrites.get())
            assertEquals("Origin/prev-hop neighbor pruning must be disabled when ingress link is stale", 1, neighborWrites.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Test
    fun `dual-role peer receiving on server link does not echo back on sibling client link`() {
        val scope = TestScope(StandardTestDispatcher())
        val tracker = BluetoothConnectionTracker(scope, mock())
        val gattServer = mock<BluetoothGattServer>()
        val serverChar = mock<BluetoothGattCharacteristic>()
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = localPeer,
            meshGraphProvider = { graph }
        )

        try {
            val serverNotifies = mockServerLink(
                tracker, "AA:BB:CC:DD:EE:01", "server-1", prevHopPeer, gattServer, serverChar
            )
            // Client sibling at the same MAC has no direct observation yet; inherits address observation
            val clientWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:01", "client-1", observedPeerID = null)
            val otherWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:03", "other-1", unprunedPeer)

            val routed = RoutedPacket(
                packet = broadcastPacket(MessageType.MESSAGE),
                peerID = originPeer,
                relayAddress = "AA:BB:CC:DD:EE:01",
                ingressLinkID = "server-1",
                previousHopPeerID = prevHopPeer
            )

            runBlocking {
                assertTrue(broadcaster.broadcastControlPacketAndAwaitAcceptance(routed, gattServer, serverChar))
            }

            assertEquals(0, serverNotifies.get())
            assertEquals(0, clientWrites.get())
            assertEquals(1, otherWrites.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Test
    fun `dual-role unverified peer receiving on server link does not echo back on sibling client link`() {
        val scope = TestScope(StandardTestDispatcher())
        val tracker = BluetoothConnectionTracker(scope, mock())
        val gattServer = mock<BluetoothGattServer>()
        val serverChar = mock<BluetoothGattCharacteristic>()
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = localPeer,
            meshGraphProvider = { graph }
        )

        try {
            // Neither server nor client role has observed a direct ANNOUNCE yet
            val serverNotifies = mockServerLink(
                tracker, "AA:BB:CC:DD:EE:01", "server-1", observedPeerID = null, gattServer, serverChar
            )
            val clientWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:01", "client-1", observedPeerID = null)
            val otherWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:03", "other-1", unprunedPeer)

            val routed = RoutedPacket(
                packet = broadcastPacket(MessageType.MESSAGE),
                peerID = originPeer,
                relayAddress = "AA:BB:CC:DD:EE:01",
                ingressLinkID = "server-1",
                previousHopPeerID = null
            )

            runBlocking {
                assertTrue(broadcaster.broadcastControlPacketAndAwaitAcceptance(routed, gattServer, serverChar))
            }

            assertEquals("Incoming server link must not be echoed", 0, serverNotifies.get())
            assertEquals("Live sibling client link on same BLE ACL must not be echoed", 0, clientWrites.get())
            assertEquals("Other peer must receive relay", 1, otherWrites.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Test
    fun `bridged packet prunes only while source transport ingress link remains current`() {
        confirmEdge(prevHopPeer, prunedNeighborPeer)

        val scope = TestScope(StandardTestDispatcher())
        val tracker = BluetoothConnectionTracker(scope, mock())
        var currentBridgedPeer: String? = prevHopPeer
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = localPeer,
            meshGraphProvider = { graph },
            isBridgedIngressCurrent = { _, expectedPeer ->
                expectedPeer != null && expectedPeer == currentBridgedPeer
            }
        )

        try {
            val neighborWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:02", "neighbor-link", prunedNeighborPeer)
            val otherWrites = mockClientLink(tracker, "AA:BB:CC:DD:EE:03", "other-link", unprunedPeer)

            val routed = RoutedPacket(
                packet = broadcastPacket(MessageType.MESSAGE),
                peerID = originPeer,
                previousHopPeerID = prevHopPeer,
                bridgedIngress = RoutedPacket.BridgedIngressOrigin("WIFI", prevHopPeer, "wifi-link-1")
            )

            runBlocking {
                assertTrue(broadcaster.broadcastControlPacketAndAwaitAcceptance(routed, null, null))
            }
            assertEquals(0, neighborWrites.get())
            assertEquals(1, otherWrites.get())

            // Complete the first in-flight GATT write on other-link before enqueueing the second send
            broadcaster.onGattClientWriteComplete("AA:BB:CC:DD:EE:03", "other-link", BluetoothGatt.GATT_SUCCESS)

            // Once source ingress link is rebound to a different peer or closed, pruning fails open
            currentBridgedPeer = unprunedPeer
            runBlocking {
                assertTrue(broadcaster.broadcastControlPacketAndAwaitAcceptance(routed, null, null))
            }
            assertEquals(1, neighborWrites.get())
            assertEquals(2, otherWrites.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 8) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
