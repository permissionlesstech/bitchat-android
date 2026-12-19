package com.bitchat.android.mesh

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.os.DeadObjectException
import com.bitchat.android.mesh.BluetoothConnectionTracker.ConnectionRole
import com.bitchat.android.mesh.BluetoothConnectionTracker.DeviceConnection
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.ui.debug.DebugPreferenceManager
import com.bitchat.android.ui.debug.DebugSettingsManager
import dagger.Lazy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.atomic.AtomicInteger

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
            myPeerID = LOCAL_PEER_ID,
            debugSettingsManager = Lazy { DebugSettingsManager(DebugPreferenceManager()) },
            transferProgressManager = TransferProgressManager(dispatcher),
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
            myPeerID = LOCAL_PEER_ID,
            debugSettingsManager = Lazy { DebugSettingsManager(DebugPreferenceManager()) },
            transferProgressManager = TransferProgressManager(dispatcher),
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
            debugSettingsManager = Lazy { DebugSettingsManager(DebugPreferenceManager()) },
            transferProgressManager = TransferProgressManager(dispatcher),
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
            myPeerID = LOCAL_PEER_ID,
            debugSettingsManager = Lazy { DebugSettingsManager(DebugPreferenceManager()) },
            transferProgressManager = TransferProgressManager(dispatcher),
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
            myPeerID = LOCAL_PEER_ID,
            debugSettingsManager = Lazy { DebugSettingsManager(DebugPreferenceManager()) },
            transferProgressManager = TransferProgressManager(dispatcher),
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
            myPeerID = LOCAL_PEER_ID,
            debugSettingsManager = Lazy { DebugSettingsManager(DebugPreferenceManager()) },
            transferProgressManager = TransferProgressManager(dispatcher),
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
