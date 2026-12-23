package com.bitchat.android.mesh

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothProfile
import android.os.Looper
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.protocol.BitchatPacket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The mesh comes back, or stays off, whatever Bluetooth, the user and the other phone do. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BluetoothMeshRecoveryTest {
    private val scheduler = TestCoroutineScheduler()
    private val stack = FakeBluetoothStack()
    private val dropped = mutableListOf<String?>()
    private lateinit var manager: BluetoothConnectionManager

    @Before
    fun setUp() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            Manifest.permission.BLUETOOTH,
            Manifest.permission.BLUETOOTH_ADMIN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        manager = BluetoothConnectionManager(
            stack.context,
            LOCAL_PEER,
            fragmentManager = null,
            requireLocationPermission = true,
            powerManager = fakePowerManager(MutableStateFlow(powerProfile(isBackground = false))),
            dispatcher = StandardTestDispatcher(scheduler)
        )
        manager.delegate = object : BluetoothConnectionManagerDelegate {
            override fun onPacketReceived(
                packet: BitchatPacket,
                peerID: String,
                device: BluetoothDevice?,
                ingressLinkID: String
            ) = Unit

            override fun onDeviceConnected(device: BluetoothDevice, linkID: String?, isClient: Boolean) = Unit

            override fun onDeviceDisconnected(device: BluetoothDevice, linkID: String?, peerID: String?) {
                dropped += peerID
            }

            override fun onRSSIUpdated(deviceAddress: String, rssi: Int) = Unit
        }
    }

    @After
    fun tearDown() {
        DebugSettingsManager.getInstance().setBleEnabled(true)
        DebugSettingsManager.getInstance().setGattServerEnabled(true)
        manager.stopServices()
        settle()
    }

    @Test
    fun `mesh comes back by itself when Bluetooth is turned off and on`() {
        manager.startServices()
        settle()
        assertRunning()

        stack.turnOff()
        settle()
        assertStopped()
        assertFalse(manager.getDebugInfo().contains("GATT Server Active: true"))

        stack.turnOn()
        settle()
        assertRunning()
        assertEquals(2, stack.serversOpened)
    }

    @Test
    fun `mesh the user turned off stays off when Bluetooth is turned off and on`() {
        manager.startServices()
        settle()
        manager.disableTransport()
        settle()
        assertStopped()

        stack.turnOff()
        settle()
        stack.turnOn()
        settle()

        assertStopped()
        assertEquals(1, stack.serversOpened)
    }

    @Test
    fun `mesh asked for while Bluetooth is off starts once it is on`() {
        stack.turnOff()

        assertTrue(manager.startServices())
        settle()
        assertStopped()

        stack.turnOn()
        settle()
        assertRunning()
    }

    @Test
    fun `mesh starts afresh even if it never heard that Bluetooth went off`() {
        manager.startServices()
        settle()

        stack.turnOff(announce = false)
        stack.turnOn()
        settle()

        assertRunning()
    }

    @Test
    fun `quickly switching Bluetooth ends in the last state with nothing left over`() {
        manager.startServices()
        repeat(6) {
            stack.turnOff()
            scheduler.advanceTimeBy(70L * it)
            stack.turnOn()
            scheduler.advanceTimeBy(110L * it)
        }
        settle()
        assertRunning()

        repeat(5) {
            stack.turnOn()
            scheduler.advanceTimeBy(150L * it)
            stack.turnOff()
        }
        settle()
        assertStopped()
    }

    @Test
    fun `quickly switching the mesh ends in the last state with nothing left over`() {
        repeat(6) {
            manager.startServices()
            scheduler.advanceTimeBy(130L * it)
            manager.disableTransport()
            scheduler.advanceTimeBy(20L * it)
        }
        settle()
        assertStopped()

        repeat(6) {
            manager.disableTransport()
            scheduler.advanceTimeBy(40L * it)
            manager.startServices()
            scheduler.advanceTimeBy(130L * it)
        }
        settle()
        assertRunning()
    }

    @Test
    fun `turning the mesh off and on without a pause gives a new server`() {
        manager.startServices()
        settle()

        manager.disableTransport()
        manager.startServices()
        settle()

        assertRunning()
        assertEquals(2, stack.serversOpened)
    }

    @Test
    fun `peers are reported gone once when Bluetooth goes off, and can return after`() {
        manager.startServices()
        settle()
        val outgoing = stack.device(ADDRESS_A)
        stack.hear(outgoing, PEER)
        stack.connections.single().establish()
        observe(ADDRESS_A, PEER)
        connectIncoming(ADDRESS_C, OTHER_PEER)

        stack.turnOff()
        settle()

        assertEquals(setOf(PEER, OTHER_PEER), dropped.toSet())
        assertEquals(2, dropped.size)
        assertEquals(0, manager.getConnectedDeviceCount())
        assertFalse(manager.hasObservedPeer(PEER))
        stack.connections.single().reportDisconnected() // comes late, and is old news
        assertEquals(2, dropped.size)

        stack.turnOn()
        settle()
        stack.hear(stack.device(ADDRESS_B), PEER)
        stack.connections.last().establish()
        observe(ADDRESS_B, PEER)
        assertTrue(manager.hasObservedPeer(PEER))
    }

    @Test
    fun `connections still being made are given up when the mesh stops`() {
        manager.startServices()
        settle()
        stack.hear(stack.device(ADDRESS_A), PEER)
        val pending = stack.connections.single()

        manager.disableTransport()
        settle()
        assertTrue(pending.closed)

        pending.establish()
        assertEquals(0, manager.getConnectedDeviceCount())
    }

    @Test
    fun `switching off one role drops its links and leaves the other running`() {
        manager.startServices()
        settle()
        connectIncoming(ADDRESS_C, OTHER_PEER)

        DebugSettingsManager.getInstance().setGattServerEnabled(false)
        settle()

        assertTrue(stack.openServers.isEmpty())
        assertTrue(stack.advertisements.isEmpty())
        assertEquals(1, stack.scans.size)
        assertEquals(listOf<String?>(OTHER_PEER), dropped)
    }

    private fun connectIncoming(address: String, peerID: String) {
        val callback = stack.openServers.values.single()
        callback.onConnectionStateChange(
            stack.device(address), BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED
        )
        observe(address, peerID)
    }

    /** The peer's announcement arrives on its link. */
    private fun observe(address: String, peerID: String) {
        val tracker = manager.part("connectionTracker") as BluetoothConnectionTracker
        val link = tracker.getAllConnections().single { it.device.address == address }
        assertTrue(manager.observePeerIfCurrent(address, link.linkID, peerID))
    }

    private fun assertRunning() {
        assertEquals("GATT servers", 1, stack.openServers.size)
        assertEquals("advertisements", 1, stack.advertisements.size)
        assertEquals("scans", 1, stack.scans.size)
    }

    private fun assertStopped() {
        assertEquals("GATT servers", 0, stack.openServers.size)
        assertEquals("advertisements", 0, stack.advertisements.size)
        assertEquals("scans", 0, stack.scans.size)
    }

    private fun BluetoothConnectionManager.part(name: String): Any =
        BluetoothConnectionManager::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)!!

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        // The scan rate limit reads the wall clock, which virtual time does not move.
        BluetoothGattClientManager::class.java.getDeclaredField("lastScanStartTime")
            .apply { isAccessible = true }
            .setLong(manager.part("clientManager"), 0L)
        scheduler.advanceTimeBy(6_000L)
        scheduler.runCurrent()
    }

    private companion object {
        const val LOCAL_PEER = "0102030405060708"
        const val PEER = "1122334455667788"
        const val OTHER_PEER = "8877665544332211"
        const val ADDRESS_A = "AA:BB:CC:DD:EE:0A"
        const val ADDRESS_B = "AA:BB:CC:DD:EE:0B"
        const val ADDRESS_C = "AA:BB:CC:DD:EE:0C"
    }
}
