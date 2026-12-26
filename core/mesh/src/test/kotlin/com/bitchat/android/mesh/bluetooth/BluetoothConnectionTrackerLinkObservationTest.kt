package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.ConnectionRole
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionTracker.DeviceConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class BluetoothConnectionTrackerLinkObservationTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val tracker = BluetoothConnectionTracker(scope, mock())

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `stale connection callbacks cannot mutate or remove replacement link`() {
        val address = "AA:BB:CC:DD:EE:FF"
        val device = mockDevice(address)

        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "link-a"))
        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "link-b"))

        assertFalse(tracker.updateDeviceConnectionIfCurrent(address, "link-a") { it.copy(rssi = -10) })
        assertNull(tracker.removeDeviceConnectionIfCurrent(address, "link-a"))
        assertFalse(tracker.isLinkCurrent(address, "link-a"))
        assertTrue(tracker.isLinkCurrent(address, "link-b"))

        assertTrue(tracker.observePeerIfCurrent(address, "link-b", PEER_ID))
        assertEquals(PEER_ID, tracker.getObservedPeerForLink(address, "link-b"))
        assertEquals(PEER_ID, tracker.getObservedPeerForAddress(address))
        assertSame(device, tracker.getDeviceConnection(address, ConnectionRole.SERVER)?.device)
    }

    @Test
    fun `one peer can remain directly observed over multiple current links`() {
        val firstAddress = "AA:BB:CC:DD:EE:01"
        val secondAddress = "AA:BB:CC:DD:EE:02"
        val firstDevice = mockDevice(firstAddress)
        val secondDevice = mockDevice(secondAddress)

        tracker.addDeviceConnection(firstAddress, DeviceConnection(device = firstDevice, role = ConnectionRole.SERVER, linkID = "link-a"))
        tracker.addDeviceConnection(secondAddress, DeviceConnection(device = secondDevice, role = ConnectionRole.SERVER, linkID = "link-b"))

        assertTrue(tracker.observePeerIfCurrent(firstAddress, "link-a", PEER_ID))
        assertTrue(tracker.observePeerIfCurrent(secondAddress, "link-b", PEER_ID))
        assertTrue(tracker.observePeerIfCurrent(secondAddress, "link-b", PEER_ID))
        assertEquals(2, tracker.getAddressPeerSnapshot().values.count { it == PEER_ID })

        assertEquals("link-a", tracker.removeDeviceConnectionIfCurrent(firstAddress, "link-a")?.linkID)
        assertEquals(PEER_ID, tracker.getObservedPeerForAddress(secondAddress))
        assertTrue(tracker.hasObservedPeer(PEER_ID))
    }

    @Test
    fun `simultaneous server and client links at the same address coexist without clobbering observations or subscriptions`() {
        val address = "AA:BB:CC:DD:EE:10"
        val device = mockDevice(address)
        val clientGatt = mock<BluetoothGatt>()
        val clientChar = mock<BluetoothGattCharacteristic>()

        tracker.addDeviceConnection(
            address,
            DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-link-1")
        )
        assertTrue(tracker.setServerSubscribedIfCurrent(address, "server-link-1", subscribed = true))
        assertTrue(tracker.observePeerIfCurrent(address, "server-link-1", PEER_ID))

        tracker.addDeviceConnection(
            address,
            DeviceConnection(device = device, gatt = clientGatt, role = ConnectionRole.CLIENT, linkID = "client-link-1")
        )

        assertEquals(2, tracker.getConnectedDeviceCount())
        assertEquals(PEER_ID, tracker.getObservedPeerForAddress(address))
        assertEquals(1, tracker.getSubscribedServerConnections().size)

        assertTrue(
            tracker.updateDeviceConnectionIfCurrent(address, "client-link-1") {
                it.copy(characteristic = clientChar)
            }
        )
        assertTrue(tracker.observePeerIfCurrent(address, "server-link-1", PEER_ID))
        assertTrue(tracker.observePeerIfCurrent(address, "client-link-1", PEER_ID))

        val removedClient = tracker.removeDeviceConnectionIfCurrent(address, "client-link-1")
        assertEquals("client-link-1", removedClient?.linkID)
        assertEquals(PEER_ID, removedClient?.observedPeerID)
        assertTrue(tracker.isConnected(address))
        assertEquals(1, tracker.getConnectedDeviceCount())
        assertEquals(PEER_ID, tracker.getObservedPeerForAddress(address))
        assertEquals(1, tracker.getSubscribedServerConnections().size)
        assertTrue(tracker.observePeerIfCurrent(address, "server-link-1", PEER_ID))
    }

    @Test
    fun `two roles observing different peers at one address remain both visible via hasObservedPeer`() {
        val address = "AA:BB:CC:DD:EE:11"
        val device = mockDevice(address)

        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-1"))
        tracker.addDeviceConnection(address, DeviceConnection(device = device, gatt = mock(), role = ConnectionRole.CLIENT, linkID = "client-1"))
        assertTrue(tracker.observePeerIfCurrent(address, "server-1", PEER_ID))
        assertTrue(tracker.observePeerIfCurrent(address, "client-1", OTHER_PEER_ID))

        assertTrue(tracker.hasObservedPeer(PEER_ID))
        assertTrue(tracker.hasObservedPeer(OTHER_PEER_ID))
        assertEquals(PEER_ID, tracker.getObservedPeerForLink(address, "server-1"))
        assertEquals(OTHER_PEER_ID, tracker.getObservedPeerForLink(address, "client-1"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `stop disconnects and closes all active client GATT handles even when scope cancels immediately`() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val localTracker = BluetoothConnectionTracker(testScope, mock())
        val address = "AA:BB:CC:DD:EE:13"
        val device = mockDevice(address)
        val clientGatt = mock<BluetoothGatt>()

        localTracker.addDeviceConnection(
            address,
            DeviceConnection(device = device, gatt = clientGatt, role = ConnectionRole.CLIENT, linkID = "client-link-1")
        )

        localTracker.stop()
        // Mirror BluetoothConnectionManager.stopServices(): cancel the scope immediately after stop().
        testScope.cancel()
        dispatcher.scheduler.runCurrent()

        verify(clientGatt).disconnect()
        verify(clientGatt).close()
        assertEquals(0, localTracker.getConnectedDeviceCount())
    }

    @Test
    fun `removeDeviceConnectionIfCurrent returns only the removed link observed peer and never another role or replacement peer`() {
        val address = "AA:BB:CC:DD:EE:14"
        val device = mockDevice(address)

        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-1"))
        assertTrue(tracker.observePeerIfCurrent(address, "server-1", PEER_ID))

        // Unobserved client link disconnects -> must return observedPeerID == null and leave server intact.
        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.CLIENT, linkID = "client-1"))
        val removedClient = tracker.removeDeviceConnectionIfCurrent(address, "client-1")
        assertEquals("client-1", removedClient?.linkID)
        assertNull(removedClient?.observedPeerID)
        assertEquals(PEER_ID, tracker.getObservedPeerForAddress(address))

        // Stale server link replaced by server-2 -> late removal of server-1 must return null.
        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-2"))
        assertTrue(tracker.observePeerIfCurrent(address, "server-2", OTHER_PEER_ID))
        assertNull(tracker.removeDeviceConnectionIfCurrent(address, "server-1"))
        assertEquals(OTHER_PEER_ID, tracker.getObservedPeerForAddress(address))
    }

    @Test
    fun `setServerSubscribedIfCurrent rejects stale server links and handles unsubscribe`() {
        val address = "AA:BB:CC:DD:EE:15"
        val device = mockDevice(address)

        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-1"))
        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-2"))

        assertFalse(tracker.setServerSubscribedIfCurrent(address, "server-1", subscribed = true))
        assertTrue(tracker.getSubscribedServerConnections().isEmpty())

        assertTrue(tracker.setServerSubscribedIfCurrent(address, "server-2", subscribed = true))
        assertEquals(listOf("server-2"), tracker.getSubscribedServerConnections().map { it.linkID })

        assertTrue(tracker.setServerSubscribedIfCurrent(address, "server-2", subscribed = false))
        assertTrue(tracker.getSubscribedServerConnections().isEmpty())
    }

    @Test
    fun `isPeerConnected and hasUsableConnection require subscribed server link or client link`() {
        val address = "AA:BB:CC:DD:EE:16"
        val device = mockDevice(address)

        tracker.addDeviceConnection(address, DeviceConnection(device = device, role = ConnectionRole.SERVER, linkID = "server-1"))
        assertTrue(tracker.observePeerIfCurrent(address, "server-1", PEER_ID))
        assertFalse(tracker.isPeerConnected(PEER_ID))
        assertFalse(tracker.hasUsableConnection(address))

        assertTrue(tracker.setServerSubscribedIfCurrent(address, "server-1", subscribed = true))
        assertTrue(tracker.isPeerConnected(PEER_ID))
        assertTrue(tracker.hasUsableConnection(address))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `displaced same-role client link disconnects and schedules close of previous BluetoothGatt`() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val localTracker = BluetoothConnectionTracker(testScope, mock())
        val address = "AA:BB:CC:DD:EE:17"
        val device = mockDevice(address)
        val oldGatt = mock<BluetoothGatt>()
        val newGatt = mock<BluetoothGatt>()

        localTracker.addDeviceConnection(
            address,
            DeviceConnection(device = device, gatt = oldGatt, role = ConnectionRole.CLIENT, linkID = "client-1")
        )
        localTracker.addDeviceConnection(
            address,
            DeviceConnection(device = device, gatt = newGatt, role = ConnectionRole.CLIENT, linkID = "client-2")
        )

        verify(oldGatt).disconnect()
        testScope.advanceTimeBy(1_000L)
        testScope.runCurrent()
        verify(oldGatt).close()
        assertFalse(localTracker.isLinkCurrent(address, "client-1"))
        assertTrue(localTracker.isLinkCurrent(address, "client-2"))
    }

    @Test
    fun `canConnectAsClient counts unique addresses and eviction drops redundant client before sole peer link`() {
        val dualAddr = "AA:BB:CC:DD:EE:18"
        val soleAddr = "AA:BB:CC:DD:EE:19"
        val dualDevice = mockDevice(dualAddr)
        val soleDevice = mockDevice(soleAddr)

        // Peer B has only an older client link (connectedAt = 100).
        tracker.addDeviceConnection(
            soleAddr,
            DeviceConnection(device = soleDevice, gatt = mock(), characteristic = mock(), role = ConnectionRole.CLIENT, connectedAt = 100L, linkID = "sole-client")
        )
        // Peer A has both a subscribed server link and a newer redundant client link (connectedAt = 200).
        tracker.addDeviceConnection(
            dualAddr,
            DeviceConnection(device = dualDevice, role = ConnectionRole.SERVER, connectedAt = 150L, linkID = "dual-server", isSubscribed = true)
        )
        tracker.addDeviceConnection(
            dualAddr,
            DeviceConnection(device = dualDevice, gatt = mock(), characteristic = mock(), role = ConnectionRole.CLIENT, connectedAt = 200L, linkID = "dual-client")
        )

        // Two unique addresses < maxOverall=3 -> a third unique peer can still connect.
        assertTrue(tracker.canConnectAsClient(maxOverall = 3, maxClient = 3))

        // When enforcing maxOverall=2 across 3 links, evict the redundant client on dualAddr
        // rather than disconnecting soleAddr's only link.
        val toEvict = tracker.getConnectionsToEvict(maxOverall = 2, maxServer = 2, maxClient = 2)
        assertEquals(listOf("dual-client"), toEvict.map { it.linkID })
    }

    private fun mockDevice(address: String): BluetoothDevice {
        val device = mock<BluetoothDevice>()
        whenever(device.address).thenReturn(address)
        return device
    }

    private companion object {
        const val PEER_ID = "0011223344556677"
        const val OTHER_PEER_ID = "8899aabbccddeeff"
    }
}
