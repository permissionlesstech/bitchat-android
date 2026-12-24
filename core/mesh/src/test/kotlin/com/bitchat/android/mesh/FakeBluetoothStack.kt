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
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.os.ParcelUuid
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Stands in for Android's Bluetooth: it remembers what an app has open, and forgets all of it
 * when Bluetooth goes off, as the real one does.
 */
@Suppress("DEPRECATION")
internal class FakeBluetoothStack(var isOn: Boolean = true) {
    val openServers = LinkedHashMap<BluetoothGattServer, BluetoothGattServerCallback>()
    val advertisements = mutableListOf<AdvertiseCallback>()
    val scans = mutableListOf<ScanCallback>()
    val connections = mutableListOf<Connection>()
    /** Whether scanner and advertiser are there, which may lag behind [isOn]. */
    var isLeReady = true
    var serversOpened = 0
        private set

    /** An outgoing GATT connection of the app under test. */
    class Connection(val device: BluetoothDevice, val callback: BluetoothGattCallback) {
        var closed = false
        var disconnectRequested = false
        var subscriptions = 0
        var hasMeshService = true
        var subscribeError: RuntimeException? = null
        private val descriptor = mock<BluetoothGattDescriptor>()
        private val characteristic = mock<BluetoothGattCharacteristic> {
            on { getDescriptor(AppConstants.Mesh.Gatt.DESCRIPTOR_UUID) } doReturn descriptor
        }
        private val service = mock<BluetoothGattService> {
            on { getCharacteristic(AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID) } doReturn characteristic
        }
        val gatt: BluetoothGatt = mock {
            on { this.device } doReturn this@Connection.device
            on { getService(AppConstants.Mesh.Gatt.SERVICE_UUID) } doAnswer { service.takeIf { hasMeshService } }
            on { writeDescriptor(any()) } doAnswer { subscribeError?.let { throw it }; subscriptions++; true }
            on { disconnect() } doAnswer { disconnectRequested = true }
            on { close() } doAnswer { closed = true }
        }

        fun receive(packet: BitchatPacket) {
            val notified = mock<BluetoothGattCharacteristic> { on { value } doReturn packet.toBinaryData()!! }
            callback.onCharacteristicChanged(gatt, notified)
        }

        /** The peer answers, up to a link that is ready for use. */
        fun establish() {
            callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothGatt.STATE_CONNECTED)
            callback.onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)
            callback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
        }

        fun reportDisconnected() =
            callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothGatt.STATE_DISCONNECTED)
    }

    private val advertiser = mock<BluetoothLeAdvertiser> {
        on { startAdvertising(any(), any(), any(), any()) } doAnswer {
            advertisements += it.getArgument<AdvertiseCallback>(3)
        }
        on { stopAdvertising(any()) } doAnswer {
            advertisements -= it.getArgument<AdvertiseCallback>(0)
        }
    }
    private val scanner = mock<BluetoothLeScanner> {
        on { startScan(any<List<ScanFilter>>(), any(), any<ScanCallback>()) } doAnswer {
            scans += it.getArgument<ScanCallback>(2)
        }
        on { stopScan(any<ScanCallback>()) } doAnswer {
            scans -= it.getArgument<ScanCallback>(0)
        }
    }
    val adapter: BluetoothAdapter = mock {
        on { isEnabled } doAnswer { isOn }
        on { isMultipleAdvertisementSupported } doReturn true
        on { bluetoothLeAdvertiser } doAnswer { advertiser.takeIf { isOn && isLeReady } }
        on { bluetoothLeScanner } doAnswer { scanner.takeIf { isOn && isLeReady } }
    }
    private val manager = mock<BluetoothManager> {
        on { this.adapter } doReturn this@FakeBluetoothStack.adapter
        on { openGattServer(any(), any()) } doAnswer { call -> openServer(call.getArgument(1)) }
    }
    val context: Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getSystemService(name: String): Any? =
            if (name == Context.BLUETOOTH_SERVICE) manager else super.getSystemService(name)
    }

    private fun openServer(callback: BluetoothGattServerCallback): BluetoothGattServer? {
        if (!isOn) return null
        serversOpened++
        val server = mock<BluetoothGattServer>()
        whenever(server.close()).thenAnswer { openServers -= server; null }
        openServers[server] = callback
        return server
    }

    fun turnOff(announce: Boolean = true) {
        isOn = false
        openServers.clear()
        advertisements.clear()
        scans.clear()
        if (announce) announce(BluetoothAdapter.STATE_OFF)
    }

    fun turnOn() {
        isOn = true
        announce(BluetoothAdapter.STATE_ON)
    }

    private fun announce(state: Int) {
        RuntimeEnvironment.getApplication().sendBroadcast(
            Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, state)
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    fun device(address: String): BluetoothDevice = mock {
        on { this.address } doReturn address
        on { connectGatt(anyOrNull(), any(), any(), any()) } doAnswer { call ->
            Connection(mock, call.getArgument(2)).also { connections += it }.gatt
        }
    }

    /** The app hears [peerID] advertising at [device]'s address. */
    fun hear(device: BluetoothDevice, peerID: String) {
        val service = ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID)
        val record = mock<ScanRecord> {
            on { serviceUuids } doReturn listOf(service)
            on { getServiceData(service) } doReturn
                peerID.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }
        val result = mock<ScanResult> {
            on { this.device } doReturn device
            on { rssi } doReturn -40
            on { scanRecord } doReturn record
        }
        scans.toList().forEach { it.onScanResult(1, result) }
    }
}

/** A charging phone; it scans without pause while [isBackground] is false. */
internal fun powerProfile(isBackground: Boolean) = PowerProfileResolver.resolve(
    batteryLevel = 100,
    isCharging = true,
    isBackground = isBackground,
    hasDirectPeers = false
)

internal fun fakePowerManager(profile: StateFlow<PowerManager.RuntimePerformanceProfile>): PowerManager = mock {
    on { this.profile } doReturn profile
    on { getScanSettings() } doReturn ScanSettings.Builder().build()
    on { getAdvertiseSettings() } doReturn AdvertiseSettings.Builder().build()
    on { getRSSIThreshold() } doReturn -95
}

/** The scan rate limit reads the wall clock, which virtual time does not move: forget the last start. */
internal fun BluetoothGattClientManager.allowNextScanStart() {
    val scanner = BluetoothGattClientManager::class.java.getDeclaredField("scanner")
        .apply { isAccessible = true }
        .get(this)
    BluetoothMeshScanner::class.java.getDeclaredField("lastScanStartTime")
        .apply { isAccessible = true }
        .setLong(scanner, 0L)
}
