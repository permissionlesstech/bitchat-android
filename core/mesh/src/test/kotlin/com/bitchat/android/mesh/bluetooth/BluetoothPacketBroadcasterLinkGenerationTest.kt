package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.os.DeadObjectException
import com.bitchat.android.features.video.LiveVideoEntry
import com.bitchat.android.features.video.LiveVideoTrack
import com.bitchat.android.features.video.VideoBurstPacket
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.ConnectionRole
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.DeviceConnection
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothPacketBroadcasterLinkGenerationTest {

    @Suppress("DEPRECATION")
    @Test
    fun `link replacement at same address stops obsolete retries while replacement link drains`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val address = "AA:BB:CC:DD:EE:01"
        val device = mockDevice(address)

        val oldChar = mock<BluetoothGattCharacteristic>()
        val oldGatt = mock<BluetoothGatt>()
        val oldWriteAttempts = AtomicInteger(0)
        whenever(oldGatt.writeCharacteristic(any())).thenAnswer {
            oldWriteAttempts.incrementAndGet()
            false // Reject initial write so broadcaster schedules a retry
        }

        val newChar = mock<BluetoothGattCharacteristic>()
        val newGatt = mock<BluetoothGatt>()
        val newWriteAttempts = AtomicInteger(0)
        whenever(newGatt.writeCharacteristic(any())).thenAnswer {
            newWriteAttempts.incrementAndGet()
            true
        }

        try {
            tracker.addDeviceConnection(
                address,
                DeviceConnection(
                    device = device,
                    gatt = oldGatt,
                    characteristic = oldChar,
                    role = ConnectionRole.CLIENT,
                    linkID = "link-gen-1"
                )
            )

            val packet = testMessagePacket()
            assertTrue(
                broadcaster.sendPacketToLink(
                    routed = RoutedPacket(packet),
                    deviceAddress = address,
                    linkID = "link-gen-1",
                    gattServer = null,
                    characteristic = null
                )
            )
            assertEquals(1, oldWriteAttempts.get())

            tracker.addDeviceConnection(
                address,
                DeviceConnection(
                    device = device,
                    gatt = newGatt,
                    characteristic = newChar,
                    role = ConnectionRole.CLIENT,
                    linkID = "link-gen-2"
                )
            )

            scope.advanceTimeBy(1_000L)
            scope.runCurrent()
            assertEquals(1, oldWriteAttempts.get())

            assertTrue(
                broadcaster.sendPacketToLink(
                    routed = RoutedPacket(packet),
                    deviceAddress = address,
                    linkID = "link-gen-2",
                    gattServer = null,
                    characteristic = null
                )
            )
            assertEquals(1, newWriteAttempts.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `server notification retries survive simultaneous client connect and disconnect at the same address`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val address = "AA:BB:CC:DD:EE:02"
        val peerID = REMOTE_PEER_ID
        val device = mockDevice(address)

        val serverChar = mock<BluetoothGattCharacteristic>()
        val serverGatt = mock<BluetoothGattServer>()
        val notifyAttempts = AtomicInteger(0)
        whenever(serverGatt.notifyCharacteristicChanged(eq(device), eq(serverChar), eq(false))).thenAnswer {
            notifyAttempts.incrementAndGet() > 1
        }

        try {
            tracker.addDeviceConnection(
                address,
                DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-gen-1")
            )
            assertTrue(tracker.setServerSubscribedIfCurrent(address, "server-gen-1", subscribed = true))
            assertTrue(tracker.observePeerIfCurrent(address, "server-gen-1", peerID))

            val packet = testMessagePacket()
            assertTrue(
                broadcaster.sendPacketToLink(
                    routed = RoutedPacket(packet),
                    deviceAddress = address,
                    linkID = "server-gen-1",
                    gattServer = serverGatt,
                    characteristic = serverChar
                )
            )
            assertEquals(1, notifyAttempts.get())

            // Coexisting client link connects then disconnects before the retry fires.
            tracker.addDeviceConnection(
                address,
                DeviceConnection(device = device, gatt = mock(), role = ConnectionRole.CLIENT, linkID = "client-gen-1")
            )
            assertEquals("client-gen-1", tracker.removeDeviceConnectionIfCurrent(address, "client-gen-1")?.linkID)

            scope.advanceTimeBy(100L)
            scope.runCurrent()
            assertEquals(2, notifyAttempts.get())

            assertTrue(
                broadcaster.sendPacketToPeer(
                    routed = RoutedPacket(packet),
                    targetPeerID = peerID,
                    gattServer = serverGatt,
                    characteristic = serverChar
                )
            )
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `DeadObjectException drops dead link, notifies callback, and falls back to live sibling client link`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val deadLinks = mutableListOf<Pair<String, String>>()
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID,
            onDeadLink = { addr, linkID -> deadLinks += addr to linkID }
        )

        val address = "AA:BB:CC:DD:EE:03"
        val device = mockDevice(address)
        val deadServerChar = mock<BluetoothGattCharacteristic>()
        val deadServer = mock<BluetoothGattServer>()
        val serverAttempts = AtomicInteger(0)
        whenever(deadServer.notifyCharacteristicChanged(eq(device), eq(deadServerChar), eq(false))).thenAnswer {
            serverAttempts.incrementAndGet()
            // Also exercises wrapped DeadObjectException (e.g. DeadSystemRuntimeException).
            throw RuntimeException("binder died", DeadObjectException("Bluetooth binder died"))
        }

        val liveClientChar = mock<BluetoothGattCharacteristic>()
        val liveClientGatt = mock<BluetoothGatt>()
        val clientAttempts = AtomicInteger(0)
        whenever(liveClientGatt.writeCharacteristic(any())).thenAnswer {
            clientAttempts.incrementAndGet()
            true
        }

        try {
            tracker.addDeviceConnection(
                address,
                DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "dead-server-1", isSubscribed = true)
            )
            tracker.observePeerIfCurrent(address, "dead-server-1", REMOTE_PEER_ID)

            tracker.addDeviceConnection(
                address,
                DeviceConnection(
                    device = device,
                    gatt = liveClientGatt,
                    characteristic = liveClientChar,
                    role = ConnectionRole.CLIENT,
                    linkID = "live-client-1"
                )
            )
            tracker.observePeerIfCurrent(address, "live-client-1", REMOTE_PEER_ID)

            // sendPacketToPeer tries dead server first, gets fatal false, invokes onDeadLink,
            // and seamlessly falls back to the live client link.
            assertTrue(
                broadcaster.sendPacketToPeer(
                    routed = RoutedPacket(testMessagePacket()),
                    targetPeerID = REMOTE_PEER_ID,
                    gattServer = deadServer,
                    characteristic = deadServerChar
                )
            )
            assertEquals(1, serverAttempts.get())
            assertEquals(1, clientAttempts.get())
            assertEquals(listOf(address to "dead-server-1"), deadLinks)

            // No infinite retry loop on the dead server queue.
            scope.advanceTimeBy(5_000L)
            scope.runCurrent()
            assertEquals(1, serverAttempts.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `broadcast deduplicates data packets on dual-role address but warms both roles with ANNOUNCE`() = runBlocking {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val address = "AA:BB:CC:DD:EE:05"
        val device = mockDevice(address)
        val serverChar = mock<BluetoothGattCharacteristic>()
        val serverGatt = mock<BluetoothGattServer>()
        val serverSends = AtomicInteger(0)
        whenever(serverGatt.notifyCharacteristicChanged(eq(device), eq(serverChar), eq(false))).thenAnswer {
            serverSends.incrementAndGet()
            true
        }

        val clientChar = mock<BluetoothGattCharacteristic>()
        val clientGatt = mock<BluetoothGatt>()
        val clientSends = AtomicInteger(0)
        whenever(clientGatt.writeCharacteristic(any())).thenAnswer {
            clientSends.incrementAndGet()
            true
        }

        try {
            tracker.addDeviceConnection(
                address,
                DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-1", isSubscribed = true)
            )
            tracker.addDeviceConnection(
                address,
                DeviceConnection(
                    device = device,
                    gatt = clientGatt,
                    characteristic = clientChar,
                    role = ConnectionRole.CLIENT,
                    linkID = "client-1"
                )
            )

            // Regular broadcast message must only transmit once to the dual-role address.
            val msgAccepted = broadcaster.broadcastControlPacketAndAwaitAcceptance(
                routed = RoutedPacket(testMessagePacket(recipientID = SpecialRecipients.BROADCAST)),
                gattServer = serverGatt,
                characteristic = serverChar
            )
            assertTrue(msgAccepted)
            assertEquals(1, serverSends.get())
            assertEquals(0, clientSends.get())

            // Complete the server notification before sending ANNOUNCE.
            broadcaster.onGattServerNotificationComplete(address, "server-1", BluetoothGatt.GATT_SUCCESS)

            // ANNOUNCE broadcasts to both roles so both links warm observedPeerID on the remote peer.
            val announcePacket = BitchatPacket(
                version = 1u,
                type = MessageType.ANNOUNCE.value,
                senderID = MeshPacketUtils.hexStringToByteArray(LOCAL_PEER_ID),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = 1_700_000_000_000uL,
                payload = byteArrayOf(1, 2, 3),
                ttl = 7u
            )
            val announceAccepted = broadcaster.broadcastControlPacketAndAwaitAcceptance(
                routed = RoutedPacket(announcePacket),
                gattServer = serverGatt,
                characteristic = serverChar
            )
            assertTrue(announceAccepted)
            assertEquals(2, serverSends.get())
            assertEquals(1, clientSends.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `unsubscribing server link stops queued notifications from continuing after completion`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val address = "AA:BB:CC:DD:EE:06"
        val device = mockDevice(address)
        val serverChar = mock<BluetoothGattCharacteristic>()
        val serverGatt = mock<BluetoothGattServer>()
        val notifyAttempts = AtomicInteger(0)
        whenever(serverGatt.notifyCharacteristicChanged(eq(device), eq(serverChar), eq(false))).thenAnswer {
            notifyAttempts.incrementAndGet()
            true
        }

        try {
            tracker.addDeviceConnection(
                address,
                DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-1", isSubscribed = true)
            )
            val pkt = testMessagePacket()
            assertTrue(broadcaster.sendPacketToLink(RoutedPacket(pkt), address, "server-1", serverGatt, serverChar))
            assertTrue(broadcaster.sendPacketToLink(RoutedPacket(pkt), address, "server-1", serverGatt, serverChar))
            assertEquals(1, notifyAttempts.get())

            // Remote central unsubscribes while the second packet is queued.
            assertTrue(tracker.setServerSubscribedIfCurrent(address, "server-1", subscribed = false))
            broadcaster.onServerLinkUnsubscribed(address, "server-1")

            // Completion of the first packet must NOT start the queued second notification.
            broadcaster.onGattServerNotificationComplete(address, "server-1", BluetoothGatt.GATT_SUCCESS)
            assertEquals(1, notifyAttempts.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Test
    fun `sendPacketToPeer rejects unready client connection without characteristic`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val address = "AA:BB:CC:DD:EE:04"
        val device = mockDevice(address)

        try {
            tracker.addDeviceConnection(
                address,
                DeviceConnection(
                    device = device,
                    gatt = mock(),
                    characteristic = null,
                    role = ConnectionRole.CLIENT,
                    linkID = "unready-client"
                )
            )
            assertTrue(tracker.observePeerIfCurrent(address, "unready-client", REMOTE_PEER_ID))

            assertFalse(
                broadcaster.sendPacketToPeer(
                    routed = RoutedPacket(testMessagePacket()),
                    targetPeerID = REMOTE_PEER_ID,
                    gattServer = null,
                    characteristic = null
                )
            )
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `live video relay falls back to forwarding when neighbor pruning would suppress all paths`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val originPeer = "a1a2a3a4a5a6a7a8"
        val viewerPeer = REMOTE_PEER_ID
        val viewerAddress = "AA:BB:CC:DD:EE:05"
        val viewerDevice = mockDevice(viewerAddress)
        val char = mock<BluetoothGattCharacteristic>()
        val gatt = mock<BluetoothGatt>()
        val writes = AtomicInteger(0)
        whenever(gatt.writeCharacteristic(any())).thenAnswer {
            writes.incrementAndGet()
            true
        }

        val graph = com.bitchat.android.mesh.graph.MeshGraphService.getInstance()
        try {
            // Simulate a stale mesh graph showing origin and viewer as mutual direct neighbors
            // even though their direct link has dropped and this relay is the only working path.
            graph.updateFromAnnouncement(originPeer, "origin", listOf(viewerPeer), 1uL)
            graph.updateFromAnnouncement(viewerPeer, "viewer", listOf(originPeer), 1uL)
            assertTrue(graph.isConfirmedNeighbor(originPeer, viewerPeer))

            tracker.addDeviceConnection(
                viewerAddress,
                DeviceConnection(
                    device = viewerDevice,
                    gatt = gatt,
                    characteristic = char,
                    role = ConnectionRole.CLIENT,
                    linkID = "relay-to-viewer"
                )
            )
            assertTrue(tracker.observePeerIfCurrent(viewerAddress, "relay-to-viewer", viewerPeer))

            val videoPacket = BitchatPacket(
                version = 1u,
                type = MessageType.VIDEO_FRAME.value,
                senderID = MeshPacketUtils.hexStringToByteArray(originPeer),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = 1_700_000_000_000uL,
                payload = ByteArray(24) { it.toByte() },
                ttl = 5u
            )

            val accepted = runBlocking {
                broadcaster.broadcastControlPacketAndAwaitAcceptance(
                    routed = RoutedPacket(videoPacket, peerID = originPeer, liveMedia = true),
                    gattServer = null,
                    characteristic = null
                )
            }
            scope.runCurrent()

            assertTrue("relay must fall back when pruning leaves no forwarding path", accepted)
            assertEquals(1, writes.get())
        } finally {
            com.bitchat.android.mesh.graph.MeshGraphService.resetForTesting()
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `non-live traffic jumps ahead of queued live media and bypasses live sub-quota`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val address = "AA:BB:CC:DD:EE:09"
        val device = mockDevice(address)
        val char = mock<BluetoothGattCharacteristic>()
        val writtenPayloads = mutableListOf<ByteArray>()
        var lastSetValue: ByteArray? = null
        whenever(char.setValue(any<ByteArray>())).thenAnswer { inv ->
            lastSetValue = (inv.arguments[0] as ByteArray).copyOf()
            true
        }
        val gatt = mock<BluetoothGatt>()
        whenever(gatt.writeCharacteristic(any())).thenAnswer {
            lastSetValue?.let { writtenPayloads += it }
            true
        }

        try {
            tracker.addDeviceConnection(
                address,
                DeviceConnection(
                    device = device,
                    gatt = gatt,
                    characteristic = char,
                    role = ConnectionRole.CLIENT,
                    linkID = "live-prio-client"
                )
            )
            assertTrue(tracker.observePeerIfCurrent(address, "live-prio-client", REMOTE_PEER_ID))

            fun liveVideoPacket(seq: Int) = BitchatPacket(
                version = 1u,
                type = MessageType.VIDEO_FRAME.value,
                senderID = MeshPacketUtils.hexStringToByteArray(LOCAL_PEER_ID),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = 1_700_000_000_000uL + seq.toULong(),
                payload = byteArrayOf(0x56, seq.toByte(), 0x01, 0x02),
                ttl = 1u
            )

            // Fill the live media sub-quota completely; index 0 is in-flight, 1..cap-1 are queued.
            val cap = BluetoothPacketBroadcaster.MAX_PENDING_LIVE_SENDS_PER_LINK
            repeat(cap) { idx ->
                val ok = runBlocking {
                    broadcaster.broadcastControlPacketAndAwaitAcceptance(
                        routed = RoutedPacket(liveVideoPacket(idx), liveMedia = true),
                        gattServer = null,
                        characteristic = null
                    )
                }
                assertTrue("live frame $idx within sub-quota must be accepted", ok)
            }
            // Once the per-link live sub-quota is full, a newer frame takes the place of the
            // oldest one still waiting: late media is worth less than fresh media.
            val overQuota = runBlocking {
                broadcaster.broadcastControlPacketAndAwaitAcceptance(
                    routed = RoutedPacket(liveVideoPacket(cap), liveMedia = true),
                    gattServer = null,
                    characteristic = null
                )
            }
            assertTrue("a full live queue must give up its oldest waiting frame", overQuota)

            // Non-live chat messages must still be accepted AND jump ahead of queued live frames
            // (preserving FIFO order between the two chat messages, after the in-flight live head).
            val msg1 = testMessagePacket(recipientID = MeshPacketUtils.hexStringToByteArray(REMOTE_PEER_ID))
                .copy(payload = "first-chat".toByteArray())
            val msg2 = testMessagePacket(recipientID = MeshPacketUtils.hexStringToByteArray(REMOTE_PEER_ID))
                .copy(payload = "second-chat".toByteArray())
            assertTrue(broadcaster.sendPacketToPeer(RoutedPacket(msg1), REMOTE_PEER_ID, null, null))
            assertTrue(broadcaster.sendPacketToPeer(RoutedPacket(msg2), REMOTE_PEER_ID, null, null))

            // Drain the in-flight live head + next 3 writes.
            repeat(3) {
                broadcaster.onGattClientWriteComplete(address, "live-prio-client", BluetoothGatt.GATT_SUCCESS)
            }

            assertEquals(4, writtenPayloads.size)
            val decoded = writtenPayloads.map {
                com.bitchat.android.protocol.BinaryProtocol.decode(it)!!
            }
            assertEquals(MessageType.VIDEO_FRAME.value, decoded[0].type)
            assertEquals(MessageType.MESSAGE.value, decoded[1].type)
            assertEquals("first-chat", String(decoded[1].payload))
            assertEquals(MessageType.MESSAGE.value, decoded[2].type)
            assertEquals("second-chat", String(decoded[2].payload))
            assertEquals(MessageType.VIDEO_FRAME.value, decoded[3].type)
            // Frame 1 was the oldest one waiting and was given up; frame 2 follows the chat.
            assertEquals(0, decoded[0].payload[1].toInt())
            assertEquals(2, decoded[3].payload[1].toInt())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `a full live queue gives up repair packets before media and never refuses control`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val address = "AA:BB:CC:DD:EE:0A"
        val device = mockDevice(address)
        val char = mock<BluetoothGattCharacteristic>()
        val writtenPayloads = mutableListOf<ByteArray>()
        var lastSetValue: ByteArray? = null
        whenever(char.setValue(any<ByteArray>())).thenAnswer { inv ->
            lastSetValue = (inv.arguments[0] as ByteArray).copyOf()
            true
        }
        val gatt = mock<BluetoothGatt>()
        whenever(gatt.writeCharacteristic(any())).thenAnswer {
            lastSetValue?.let { writtenPayloads += it }
            true
        }

        val streamID = ByteArray(8) { (0x40 + it).toByte() }
        fun burst(seq: Int, kind: VideoBurstPacket.Kind) = BitchatPacket(
            version = 1u,
            type = MessageType.VIDEO_FRAME.value,
            senderID = MeshPacketUtils.hexStringToByteArray(LOCAL_PEER_ID),
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = 1_700_000_000_000uL + seq.toULong(),
            payload = VideoBurstPacket.create(streamID, seq, kind)!!.encode(),
            ttl = 1u
        )
        fun media(seq: Int) = burst(
            seq,
            VideoBurstPacket.Kind.Data(
                0,
                0,
                VideoBurstPacket.encodeEntries(
                    listOf(LiveVideoEntry(LiveVideoTrack.AUDIO, false, seq, 0, 0, 1, byteArrayOf(1, 2)))
                )
            )
        )
        fun parity(seq: Int) = burst(seq, VideoBurstPacket.Kind.Parity(0, 0, 1, 1, byteArrayOf(1, 2, 3)))
        fun send(packet: BitchatPacket) = runBlocking {
            broadcaster.broadcastControlPacketAndAwaitAcceptance(
                routed = RoutedPacket(packet, liveMedia = true),
                gattServer = null,
                characteristic = null
            )
        }

        try {
            tracker.addDeviceConnection(
                address,
                DeviceConnection(
                    device = device,
                    gatt = gatt,
                    characteristic = char,
                    role = ConnectionRole.CLIENT,
                    linkID = "live-drop-client"
                )
            )
            assertTrue(tracker.observePeerIfCurrent(address, "live-drop-client", REMOTE_PEER_ID))

            // Packet 0 is in flight; 1..cap-1 wait behind it, with a repair packet at 5.
            val cap = BluetoothPacketBroadcaster.MAX_PENDING_LIVE_SENDS_PER_LINK
            repeat(cap) { seq -> assertTrue(send(if (seq == 5) parity(seq) else media(seq))) }

            // New media displaces the repair packet although older media waits ahead of it.
            assertTrue(send(media(cap)))
            // With only media waiting, a new repair packet is the one that is not sent ...
            assertFalse(send(parity(cap + 1)))
            // ... new media displaces the oldest media still waiting ...
            assertTrue(send(media(cap + 2)))
            // ... and the end of the stream is queued without displacing anything.
            assertTrue(send(burst(cap + 3, VideoBurstPacket.Kind.End(1_000, 1, 1, cap + 3))))

            repeat(cap + 2) {
                broadcaster.onGattClientWriteComplete(address, "live-drop-client", BluetoothGatt.GATT_SUCCESS)
            }
            val sequences = writtenPayloads.map {
                VideoBurstPacket.decode(com.bitchat.android.protocol.BinaryProtocol.decode(it)!!.payload)!!.sequence
            }
            val expected = listOf(0) + (2 until cap).filter { it != 5 } + listOf(cap, cap + 2, cap + 3)
            assertEquals(expected, sequences)
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun `live media chooses fresher subscribed server link over stale orphaned client link`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val tracker = BluetoothConnectionTracker(scope, mock())
        val broadcaster = BluetoothPacketBroadcaster(
            connectionScope = scope,
            connectionTracker = tracker,
            fragmentManager = null,
            myPeerID = LOCAL_PEER_ID
        )

        val now = System.currentTimeMillis()
        val staleClientAddress = "AA:BB:CC:DD:EE:10"
        val freshServerAddress = "AA:BB:CC:DD:EE:11"
        val staleDevice = mockDevice(staleClientAddress)
        val freshDevice = mockDevice(freshServerAddress)

        val staleClientChar = mock<BluetoothGattCharacteristic>()
        val staleClientGatt = mock<BluetoothGatt>()
        val staleClientWrites = AtomicInteger(0)
        whenever(staleClientGatt.writeCharacteristic(any())).thenAnswer {
            staleClientWrites.incrementAndGet()
            true
        }

        val freshServerChar = mock<BluetoothGattCharacteristic>()
        val freshServerGatt = mock<BluetoothGattServer>()
        val freshServerNotifies = AtomicInteger(0)
        whenever(freshServerGatt.notifyCharacteristicChanged(eq(freshDevice), eq(freshServerChar), eq(false))).thenAnswer {
            freshServerNotifies.incrementAndGet()
            true
        }

        try {
            // Orphaned client link from 2 minutes ago (e.g. before remote peer restarted/rotated RPA).
            tracker.addDeviceConnection(
                staleClientAddress,
                DeviceConnection(
                    device = staleDevice,
                    gatt = staleClientGatt,
                    characteristic = staleClientChar,
                    role = ConnectionRole.CLIENT,
                    connectedAt = now - 120_000L,
                    observedPeerID = REMOTE_PEER_ID,
                    lastObservedAt = now - 120_000L,
                    linkID = "stale-client"
                )
            )
            // Fresh subscribed server link observed 1 second ago.
            tracker.addDeviceConnection(
                freshServerAddress,
                DeviceConnection(
                    device = freshDevice,
                    role = ConnectionRole.SERVER,
                    connectedAt = now - 1_000L,
                    observedPeerID = REMOTE_PEER_ID,
                    lastObservedAt = now - 1_000L,
                    linkID = "fresh-server",
                    isSubscribed = true
                )
            )

            // 1) Directed DM live video must use the fresh server link instead of the orphaned client link.
            val dmLivePacket = BitchatPacket(
                version = 1u,
                type = MessageType.NOISE_ENCRYPTED.value,
                senderID = MeshPacketUtils.hexStringToByteArray(LOCAL_PEER_ID),
                recipientID = MeshPacketUtils.hexStringToByteArray(REMOTE_PEER_ID),
                timestamp = now.toULong(),
                payload = ByteArray(24) { it.toByte() },
                ttl = 7u
            )
            val dmAccepted = runBlocking {
                broadcaster.broadcastControlPacketAndAwaitAcceptance(
                    routed = RoutedPacket(dmLivePacket, liveMedia = true),
                    gattServer = freshServerGatt,
                    characteristic = freshServerChar
                )
            }
            assertTrue(dmAccepted)
            assertEquals("DM live video must skip orphaned stale client link", 0, staleClientWrites.get())
            assertEquals("DM live video must transmit on fresher subscribed server link", 1, freshServerNotifies.get())

            broadcaster.onGattServerNotificationComplete(freshServerAddress, "fresh-server", BluetoothGatt.GATT_SUCCESS)

            // 2) Public broadcast live video must also defer to the fresh server link instead of letting
            // the stale client link claim servedPeers.
            val pubLivePacket = BitchatPacket(
                version = 1u,
                type = MessageType.VIDEO_FRAME.value,
                senderID = MeshPacketUtils.hexStringToByteArray(LOCAL_PEER_ID),
                recipientID = SpecialRecipients.BROADCAST,
                timestamp = (now + 10L).toULong(),
                payload = ByteArray(24) { it.toByte() },
                ttl = 1u
            )
            val pubAccepted = runBlocking {
                broadcaster.broadcastControlPacketAndAwaitAcceptance(
                    routed = RoutedPacket(pubLivePacket, liveMedia = true),
                    gattServer = freshServerGatt,
                    characteristic = freshServerChar
                )
            }
            assertTrue(pubAccepted)
            assertEquals("Public live video must skip orphaned stale client link", 0, staleClientWrites.get())
            assertEquals("Public live video must transmit on fresher subscribed server link", 2, freshServerNotifies.get())
        } finally {
            broadcaster.shutdown()
            tracker.stop()
        }
    }

    private fun testMessagePacket(recipientID: ByteArray? = null) = BitchatPacket(
        version = 1u,
        type = MessageType.MESSAGE.value,
        senderID = MeshPacketUtils.hexStringToByteArray(LOCAL_PEER_ID),
        recipientID = recipientID,
        timestamp = 1_700_000_000_000uL,
        payload = "hello".toByteArray(),
        ttl = 5u
    )

    private fun mockDevice(address: String): BluetoothDevice {
        val device = mock<BluetoothDevice>()
        whenever(device.address).thenReturn(address)
        return device
    }

    private companion object {
        const val LOCAL_PEER_ID = "0102030405060708"
        const val REMOTE_PEER_ID = "0011223344556677"
    }
}
