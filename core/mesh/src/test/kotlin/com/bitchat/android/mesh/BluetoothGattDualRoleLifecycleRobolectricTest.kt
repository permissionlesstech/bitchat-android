package com.bitchat.android.mesh

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.content.Context
import com.bitchat.android.mesh.BluetoothConnectionTracker.ConnectionRole
import com.bitchat.android.ui.debug.DebugPreferenceManager
import com.bitchat.android.ui.debug.DebugSettingsManager
import com.bitchat.android.util.AppConstants
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@Suppress("DEPRECATION")
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BluetoothGattDualRoleLifecycleRobolectricTest {
    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(StandardTestDispatcher(scheduler))
    private lateinit var tracker: BluetoothConnectionTracker
    private lateinit var clientManager: BluetoothGattClientManager
    private lateinit var serverManager: BluetoothGattServerManager
    private lateinit var bluetoothManager: BluetoothManager
    private lateinit var adapter: BluetoothAdapter
    private lateinit var gattServer: BluetoothGattServer
    private lateinit var context: Context
    private lateinit var remoteDevice: BluetoothDevice
    private lateinit var permissionManager: BluetoothPermissionManager
    private val connects = mutableListOf<Triple<String, String?, Boolean>>()
    private val disconnects = mutableListOf<Triple<String, String?, String?>>()
    private val unsubscribes = mutableListOf<Pair<String, String>>()

    private val delegate = object : BluetoothConnectionManagerDelegate {
        override fun onPacketReceived(
            packet: com.bitchat.android.protocol.BitchatPacket,
            peerID: String,
            device: BluetoothDevice?,
            ingressLinkID: String
        ) = Unit

        override fun onDeviceConnected(device: BluetoothDevice, linkID: String?, isClient: Boolean) {
            connects += Triple(device.address, linkID, isClient)
        }

        override fun onDeviceDisconnected(device: BluetoothDevice, linkID: String?, peerID: String?) {
            disconnects += Triple(device.address, linkID, peerID)
        }

        override fun onServerLinkUnsubscribed(deviceAddress: String, linkID: String) {
            unsubscribes += deviceAddress to linkID
        }

        override fun onRSSIUpdated(deviceAddress: String, rssi: Int) = Unit
    }

    @Before
    fun setUp() {
        remoteDevice = mock {
            on { address } doReturn REMOTE_ADDRESS
        }
        val scanner = mock<BluetoothLeScanner>()
        val advertiser = mock<BluetoothLeAdvertiser>()
        gattServer = mock()
        adapter = mock {
            on { isEnabled } doReturn true
            on { bluetoothLeScanner } doReturn scanner
            on { bluetoothLeAdvertiser } doReturn advertiser
            on { isMultipleAdvertisementSupported } doReturn false
            on { getRemoteDevice(REMOTE_ADDRESS) } doReturn remoteDevice
        }
        bluetoothManager = mock {
            on { this.adapter } doReturn adapter
            on { openGattServer(any(), any()) } doReturn gattServer
        }
        context = mock {
            on { getSystemService(Context.BLUETOOTH_SERVICE) } doReturn bluetoothManager
        }
        permissionManager = mock {
            on { hasBluetoothPermissions() } doReturn true
        }
        val powerManager = mock<PowerManager>()
        val debugPreferences = DebugPreferenceManager()
        tracker = BluetoothConnectionTracker(scope, powerManager)
        clientManager = BluetoothGattClientManager(
            context = context,
            connectionScope = scope,
            connectionTracker = tracker,
            permissionManager = permissionManager,
            powerManager = powerManager,
            delegate = delegate,
            debugSettingsManager = Lazy { DebugSettingsManager(debugPreferences) },
            debugPreferenceManager = debugPreferences,
        )
        serverManager = BluetoothGattServerManager(
            context = context,
            connectionScope = scope,
            connectionTracker = tracker,
            permissionManager = permissionManager,
            powerManager = powerManager,
            delegate = delegate,
            myPeerID = LOCAL_PEER_ID,
            debugSettingsManager = Lazy { DebugSettingsManager(debugPreferences) },
            debugPreferenceManager = debugPreferences,
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `connectToAddress deduplicates in-flight and connected attempts and reports false during backoff`() {
        val gatt = mock<BluetoothGatt> {
            on { device } doReturn remoteDevice
        }
        val callbackCaptor = argumentCaptor<BluetoothGattCallback>()
        whenever(
            remoteDevice.connectGatt(any(), eq(false), callbackCaptor.capture(), eq(BluetoothDevice.TRANSPORT_LE))
        ).thenReturn(gatt)

        // First call opens one GATT connection and marks the address in-flight.
        assertTrue(clientManager.connectToAddress(REMOTE_ADDRESS))
        // Second call while genuinely in-flight returns true without opening a duplicate BluetoothGatt.
        assertTrue(clientManager.connectToAddress(REMOTE_ADDRESS))
        verify(remoteDevice, times(1)).connectGatt(any(), eq(false), any(), eq(BluetoothDevice.TRANSPORT_LE))

        // Complete MTU + service discovery -> client is now connected and pending state clears.
        val callback = callbackCaptor.firstValue
        val descriptor = mock<BluetoothGattDescriptor>()
        val characteristic = mock<BluetoothGattCharacteristic> {
            on { getDescriptor(AppConstants.Mesh.Gatt.DESCRIPTOR_UUID) } doReturn descriptor
        }
        val service = mock<BluetoothGattService> {
            on { getCharacteristic(AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID) } doReturn characteristic
        }
        whenever(gatt.getService(AppConstants.Mesh.Gatt.SERVICE_UUID)).thenReturn(service)

        callback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)
        callback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
        assertTrue(tracker.hasClientConnection(REMOTE_ADDRESS))

        // Third call while connected must still not open a duplicate BluetoothGatt.
        assertTrue(clientManager.connectToAddress(REMOTE_ADDRESS))
        verify(remoteDevice, times(1)).connectGatt(any(), eq(false), any(), eq(BluetoothDevice.TRANSPORT_LE))
    }

    @Test
    fun `connectToAddress checks permissions before arming pending connections`() {
        whenever(permissionManager.hasBluetoothPermissions()).thenReturn(false)

        assertFalse(clientManager.connectToAddress(REMOTE_ADDRESS))
        assertTrue(tracker.isConnectionAttemptAllowed(REMOTE_ADDRESS))
    }

    @Test
    fun `duplicate onMtuChanged on same client GATT does not re-register or clear peer observation`() {
        val gatt = mock<BluetoothGatt> {
            on { device } doReturn remoteDevice
        }
        val callbackCaptor = argumentCaptor<BluetoothGattCallback>()
        whenever(
            remoteDevice.connectGatt(any(), eq(false), callbackCaptor.capture(), eq(BluetoothDevice.TRANSPORT_LE))
        ).thenReturn(gatt)

        assertTrue(clientManager.connectToAddress(REMOTE_ADDRESS))
        val callback = callbackCaptor.firstValue

        callback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)
        val linkID = tracker.getDeviceConnection(REMOTE_ADDRESS, ConnectionRole.CLIENT)?.linkID
        assertNotNull(linkID)
        assertTrue(tracker.observePeerIfCurrent(REMOTE_ADDRESS, linkID!!, REMOTE_PEER_ID))

        // Second onMtuChanged on the same GATT (e.g. cached MTU + delayed requestMtu) must be ignored.
        callback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)

        verify(gatt, times(1)).discoverServices()
        assertEquals(REMOTE_PEER_ID, tracker.getObservedPeerForLink(REMOTE_ADDRESS, linkID))
        assertEquals(REMOTE_PEER_ID, tracker.getObservedPeerForAddress(REMOTE_ADDRESS))
    }

    @Test
    fun `stale onServicesDiscovered disconnects and does not clear replacement pending connection`() {
        val gatt = mock<BluetoothGatt> {
            on { device } doReturn remoteDevice
        }
        val callbackCaptor = argumentCaptor<BluetoothGattCallback>()
        whenever(
            remoteDevice.connectGatt(any(), eq(false), callbackCaptor.capture(), eq(BluetoothDevice.TRANSPORT_LE))
        ).thenReturn(gatt)

        assertTrue(clientManager.connectToAddress(REMOTE_ADDRESS))
        val staleCallback = callbackCaptor.firstValue
        staleCallback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)

        // Replace client link before staleCallback's onServicesDiscovered arrives.
        tracker.addDeviceConnection(
            REMOTE_ADDRESS,
            BluetoothConnectionTracker.DeviceConnection(
                device = remoteDevice,
                gatt = mock(),
                role = ConnectionRole.CLIENT,
                linkID = "replacement-client-link"
            )
        )

        val descriptor = mock<BluetoothGattDescriptor>()
        val characteristic = mock<BluetoothGattCharacteristic> {
            on { getDescriptor(AppConstants.Mesh.Gatt.DESCRIPTOR_UUID) } doReturn descriptor
        }
        val service = mock<BluetoothGattService> {
            on { getCharacteristic(AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID) } doReturn characteristic
        }
        whenever(gatt.getService(AppConstants.Mesh.Gatt.SERVICE_UUID)).thenReturn(service)

        staleCallback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)

        // Replacement link's pending state must still be armed and stale GATT disconnected.
        assertFalse(tracker.isConnectionAttemptAllowed(REMOTE_ADDRESS))
        verify(gatt, times(2)).disconnect() // once on displacement + once in stale onServicesDiscovered
    }

    @Test
    fun `failed client service discovery keeps retry backoff, rejects backoff reconnect, and preserves coexisting server link`() {
        val serverCallback = startServerAndCaptureCallback()

        // 1. Remote device connects to our GATT server, subscribes, and delivers a verified ANNOUNCE.
        serverCallback.onConnectionStateChange(remoteDevice, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        val serverLinkID = tracker.getServerLinkID(REMOTE_ADDRESS)
        assertNotNull(serverLinkID)
        serverCallback.onDescriptorWriteRequest(
            remoteDevice,
            1,
            mock(),
            false,
            true,
            0,
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        )
        assertTrue(tracker.observePeerIfCurrent(REMOTE_ADDRESS, serverLinkID!!, REMOTE_PEER_ID))
        assertEquals(1, tracker.getSubscribedServerConnections().size)

        // 2. Simultaneous outbound client connection negotiates MTU, then fails service discovery.
        val gatt = mock<BluetoothGatt> {
            on { device } doReturn remoteDevice
        }
        val clientCallbackCaptor = argumentCaptor<BluetoothGattCallback>()
        whenever(
            remoteDevice.connectGatt(any(), eq(false), clientCallbackCaptor.capture(), eq(BluetoothDevice.TRANSPORT_LE))
        ).thenReturn(gatt)

        assertTrue(clientManager.connectToAddress(REMOTE_ADDRESS))
        val clientCallback = clientCallbackCaptor.firstValue
        clientCallback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)
        whenever(gatt.getService(AppConstants.Mesh.Gatt.SERVICE_UUID)).thenReturn(null)
        clientCallback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
        verify(gatt).disconnect()

        clientCallback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)

        // 3. Retry backoff remains armed and connectToAddress honestly returns false during backoff.
        assertFalse(tracker.isConnectionAttemptAllowed(REMOTE_ADDRESS))
        assertFalse(clientManager.connectToAddress(REMOTE_ADDRESS))

        // 4. Coexisting server link, subscription, and observed peer are completely intact.
        assertTrue(tracker.isLinkCurrent(REMOTE_ADDRESS, serverLinkID))
        assertEquals(1, tracker.getSubscribedServerConnections().size)
        assertEquals(REMOTE_PEER_ID, tracker.getObservedPeerForAddress(REMOTE_ADDRESS))
        assertTrue(tracker.observePeerIfCurrent(REMOTE_ADDRESS, serverLinkID, REMOTE_PEER_ID))

        // 5. Failed client disconnect must report null peerID (not the live server's peerID).
        assertEquals(1, disconnects.size)
        assertNull(disconnects.single().third)
    }

    @Test
    fun `server descriptor writes reject stale links, notify unsubscribe, and stop cancels connections synchronously`() {
        val serverCallback = startServerAndCaptureCallback()

        // Descriptor write before connection (no current server link) is rejected with GATT_FAILURE.
        serverCallback.onDescriptorWriteRequest(
            remoteDevice,
            10,
            mock(),
            false,
            true,
            0,
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        )
        verify(gattServer).sendResponse(remoteDevice, 10, BluetoothGatt.GATT_FAILURE, 0, null)
        assertTrue(tracker.getSubscribedServerConnections().isEmpty())

        // Connect, subscribe, then unsubscribe.
        serverCallback.onConnectionStateChange(remoteDevice, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        val serverLinkID = tracker.getServerLinkID(REMOTE_ADDRESS)!!
        serverCallback.onDescriptorWriteRequest(
            remoteDevice,
            11,
            mock(),
            false,
            true,
            0,
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        )
        assertEquals(1, tracker.getSubscribedServerConnections().size)

        serverCallback.onDescriptorWriteRequest(
            remoteDevice,
            12,
            mock(),
            false,
            true,
            0,
            BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        )
        assertTrue(tracker.getSubscribedServerConnections().isEmpty())
        assertEquals(listOf(REMOTE_ADDRESS to serverLinkID), unsubscribes)

        // Calling serverManager.stop() immediately before tracker.stop() cancels the server connection
        // synchronously (no async race with tracker clearing links).
        serverManager.stop()
        tracker.stop()
        verify(gattServer).cancelConnection(remoteDevice)
        verify(gattServer).close()
    }

    @Test
    fun `onDeviceConnected reports exact client and server roles when both coexist at one address`() {
        val serverCallback = startServerAndCaptureCallback()
        serverCallback.onConnectionStateChange(remoteDevice, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        serverCallback.onDescriptorWriteRequest(
            remoteDevice,
            20,
            mock(),
            false,
            true,
            0,
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        )

        val gatt = mock<BluetoothGatt> {
            on { device } doReturn remoteDevice
        }
        val descriptor = mock<BluetoothGattDescriptor>()
        val characteristic = mock<BluetoothGattCharacteristic> {
            on { getDescriptor(AppConstants.Mesh.Gatt.DESCRIPTOR_UUID) } doReturn descriptor
        }
        val service = mock<BluetoothGattService> {
            on { getCharacteristic(AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID) } doReturn characteristic
        }
        whenever(gatt.getService(AppConstants.Mesh.Gatt.SERVICE_UUID)).thenReturn(service)
        val clientCallbackCaptor = argumentCaptor<BluetoothGattCallback>()
        whenever(
            remoteDevice.connectGatt(any(), eq(false), clientCallbackCaptor.capture(), eq(BluetoothDevice.TRANSPORT_LE))
        ).thenReturn(gatt)

        assertTrue(clientManager.connectToAddress(REMOTE_ADDRESS))
        val clientCallback = clientCallbackCaptor.firstValue
        clientCallback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)
        clientCallback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)

        scheduler.advanceTimeBy(300L)
        scheduler.runCurrent()

        assertTrue(connects.any { it.first == REMOTE_ADDRESS && !it.third })
        assertTrue(connects.any { it.first == REMOTE_ADDRESS && it.third })
    }

    private fun startServerAndCaptureCallback(): BluetoothGattServerCallback {
        val captor = argumentCaptor<BluetoothGattServerCallback>()
        assertTrue(serverManager.start())
        scheduler.advanceTimeBy(500L)
        scheduler.runCurrent()
        verify(bluetoothManager).openGattServer(eq(context), captor.capture())
        return captor.firstValue
    }

    private companion object {
        const val REMOTE_ADDRESS = "AA:BB:CC:DD:EE:42"
        const val LOCAL_PEER_ID = "0102030405060708"
        const val REMOTE_PEER_ID = "1122334455667788"
    }
}
