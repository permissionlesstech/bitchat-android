package com.bitchat.android.mesh

import android.bluetooth.BluetoothGatt
import android.bluetooth.le.AdvertiseCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One link per peer and one advertisement of our own, through drops, returns and mode changes. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BluetoothGattPeerReturnTest {
    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(StandardTestDispatcher(scheduler))
    private val stack = FakeBluetoothStack()
    private val profile = MutableStateFlow(powerProfile(isBackground = true))
    private val powerManager = fakePowerManager(profile)
    private val permissions = mock<BluetoothPermissionManager> {
        on { hasBluetoothPermissions() } doReturn true
    }
    private val tracker = BluetoothConnectionTracker(scope, powerManager)
    private val client = BluetoothGattClientManager(stack.context, scope, tracker, permissions, powerManager, null)
    private val server =
        BluetoothGattServerManager(stack.context, scope, tracker, permissions, powerManager, null, "0102030405060708")

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `peer that restarts its mesh on the same radio link is subscribed to again`() {
        val connection = connect()
        assertEquals(1, connection.subscriptions)

        connection.callback.onServiceChanged(connection.gatt)
        verify(connection.gatt, times(2)).discoverServices()
        connection.callback.onServicesDiscovered(connection.gatt, BluetoothGatt.GATT_SUCCESS)
        scheduler.advanceTimeBy(500)

        assertEquals(2, connection.subscriptions)
        assertFalse(connection.disconnectRequested)
        assertTrue(tracker.hasClientConnection(ADDRESS_A))
    }

    @Test
    fun `peer whose mesh is gone loses its link although the radio link is up`() {
        val connection = connect()

        connection.hasMeshService = false
        connection.callback.onServiceChanged(connection.gatt)
        connection.callback.onServicesDiscovered(connection.gatt, BluetoothGatt.GATT_SUCCESS)
        assertTrue(connection.disconnectRequested)
        connection.reportDisconnected()

        assertFalse(tracker.isPeerConnected(PEER))
        stack.hear(stack.device(ADDRESS_B), PEER)
        assertEquals("returned peer is connected to again", 2, stack.connections.size)
    }

    @Test
    fun `peer heard at two addresses gets one connection attempt`() {
        startClient()

        stack.hear(stack.device(ADDRESS_A), PEER)
        stack.hear(stack.device(ADDRESS_B), PEER)
        assertEquals(1, stack.connections.size)

        stack.connections.single().establish()
        stack.hear(stack.device(ADDRESS_B), PEER)
        assertEquals(1, stack.connections.size)
    }

    @Test
    fun `failed attempt frees the peer for its other address at once`() {
        startClient()
        stack.hear(stack.device(ADDRESS_A), PEER)

        stack.connections.single().reportDisconnected()
        stack.hear(stack.device(ADDRESS_B), PEER)

        assertEquals(listOf(ADDRESS_A, ADDRESS_B), stack.connections.map { it.device.address })
    }

    @Test
    fun `different peers are connected to side by side`() {
        startClient()

        stack.hear(stack.device(ADDRESS_A), PEER)
        stack.hear(stack.device(ADDRESS_B), "8877665544332211")

        assertEquals(2, stack.connections.size)
    }

    @Test
    fun `power mode change during start leaves one advertisement`() {
        server.start()
        scheduler.advanceTimeBy(399)
        profile.value = powerProfile(isBackground = false)
        scheduler.advanceTimeBy(1_000)
        val first = stack.advertisements.single()

        profile.value = powerProfile(isBackground = true)
        scheduler.advanceTimeBy(1_000)

        assertNotSame(first, stack.advertisements.single())
        server.stop()
        scheduler.runCurrent()
        assertTrue(stack.advertisements.isEmpty())
    }

    @Test
    fun `single-slot hardware can advertise without multiple advertisement support`() {
        stack.supportsMultipleAdvertisements = false
        assertTrue(server.start())
        scheduler.advanceTimeBy(500)
        val callback = stack.advertisements.single()

        profile.value = powerProfile(isBackground = false)
        scheduler.advanceTimeBy(1_000)
        assertNotSame(callback, stack.advertisements.single())

        server.stop()
        scheduler.runCurrent()
        assertTrue(stack.advertisements.isEmpty())
    }

    @Test
    fun `single-slot advertising that the stack does not support is not retried`() {
        stack.supportsMultipleAdvertisements = false
        assertTrue(server.start())
        scheduler.advanceTimeBy(500)

        stack.advertisements.single().onStartFailure(AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED)
        scheduler.advanceTimeBy(60_000)
        assertTrue(stack.advertisements.isEmpty())
    }

    @Test
    fun `advertising the stack refused is tried again, unless it never can work`() {
        server.start()
        scheduler.advanceTimeBy(500)

        stack.advertisements.single().onStartFailure(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR)
        scheduler.runCurrent()
        assertTrue(stack.advertisements.isEmpty())
        scheduler.advanceTimeBy(3_001)
        assertEquals(1, stack.advertisements.size)

        stack.advertisements.single().onStartFailure(AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED)
        scheduler.advanceTimeBy(60_000)
        assertTrue(stack.advertisements.isEmpty())
    }

    @Test
    fun `server the stack could not open yet is opened later`() {
        server.start()
        stack.isOn = false
        scheduler.advanceTimeBy(1_000)
        assertTrue(stack.openServers.isEmpty())

        stack.isOn = true
        scheduler.advanceTimeBy(4_000)
        assertEquals(1, stack.openServers.size)
        assertEquals(1, stack.advertisements.size)
    }

    @Test
    fun `scanner and advertiser that are not there yet are used once they are`() {
        profile.value = powerProfile(isBackground = false)
        stack.isLeReady = false
        server.start()
        startClient()
        scheduler.advanceTimeBy(1_000)
        assertTrue(stack.scans.isEmpty())
        assertTrue(stack.advertisements.isEmpty())

        stack.isLeReady = true
        scheduler.advanceTimeBy(4_000)
        assertEquals(1, stack.scans.size)
        assertEquals(1, stack.advertisements.size)
    }

    @Test
    fun `peer that connects but never answers is given up and tried again`() {
        profile.value = powerProfile(isBackground = false)
        startClient()
        stack.hear(stack.device(ADDRESS_A), PEER)
        val silent = stack.connections.single()
        silent.callback.onConnectionStateChange(
            silent.gatt, BluetoothGatt.GATT_SUCCESS, BluetoothGatt.STATE_CONNECTED
        )

        scheduler.advanceTimeBy(19_000)
        assertFalse(silent.disconnectRequested)
        scheduler.advanceTimeBy(2_000)
        assertTrue(silent.disconnectRequested)

        silent.reportDisconnected()
        stack.hear(stack.device(ADDRESS_B), PEER)
        assertEquals(2, stack.connections.size)
    }

    @Test
    fun `link in use outlives the time limit for setting it up`() {
        val connection = connect()
        scheduler.advanceTimeBy(60_000)
        assertFalse(connection.disconnectRequested)
    }

    @Test
    fun `Bluetooth service that dies while subscribing costs only the link`() {
        startClient()
        stack.hear(stack.device(ADDRESS_A), PEER)
        val connection = stack.connections.single()
        connection.subscribeError = RuntimeException("service died")

        connection.establish()
        scheduler.advanceTimeBy(500)

        assertTrue(connection.disconnectRequested)
    }

    private fun startClient() {
        client.start()
        scheduler.runCurrent()
    }

    private fun connect(): FakeBluetoothStack.Connection {
        startClient()
        stack.hear(stack.device(ADDRESS_A), PEER)
        return stack.connections.single().also {
            it.establish()
            scheduler.advanceTimeBy(500)
        }
    }

    private companion object {
        const val PEER = "1122334455667788"
        const val ADDRESS_A = "AA:BB:CC:DD:EE:0A"
        const val ADDRESS_B = "AA:BB:CC:DD:EE:0B"
    }
}
