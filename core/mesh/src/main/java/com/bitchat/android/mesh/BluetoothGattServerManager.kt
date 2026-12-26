package com.bitchat.android.mesh

import android.bluetooth.*
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.*

/**
 * Manages GATT server operations, advertising, and server-side connections.
 *
 * Everything between [start] and [stop] belongs to one run. Work and callbacks of an ended run do
 * nothing, so nothing left over from it can touch the next one.
 */
class BluetoothGattServerManager(
    private val context: Context,
    private val connectionScope: CoroutineScope,
    private val connectionTracker: BluetoothConnectionTracker,
    private val permissionManager: BluetoothPermissionManager,
    private val powerManager: PowerManager,
    private val delegate: BluetoothConnectionManagerDelegate?,
    private val myPeerID: String
) {
    
    companion object {
        private const val TAG = "BluetoothGattServerManager"
        private const val SERVER_SETTLE_MS = 100L     // lets the stack release a previous server
        private const val ADVERTISE_SETTLE_MS = 300L  // lets the server, or a mode change, settle
        private const val RETRY_BASE_MS = 3_000L      // backoff step for transient failures
        private const val MAX_RETRY_DELAY_MS = 30_000L
    }
    
    // Core Bluetooth components
    private val bluetoothManager: BluetoothManager = 
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter

    // GATT server for peripheral mode (link generations live in connectionTracker)
    private val lock = Any()
    private var run: CoroutineScope? = null // guarded by lock
    @Volatile private var gattServer: BluetoothGattServer? = null
    @Volatile private var characteristic: BluetoothGattCharacteristic? = null

    /**
     * Disconnect a specific device (used by ConnectionManager to enforce overall limits)
     */
    fun disconnectDevice(device: BluetoothDevice) {
        try {
            gattServer?.cancelConnection(device)
        } catch (e: Exception) {
            Log.w(TAG, "Error disconnecting device ${device.address}: ${e.message}")
        }
    }
    
    /**
     * Start the GATT server and advertise it until [stop]. Does nothing when already running.
     */
    fun start(): Boolean {
        if (!permissionManager.hasBluetoothPermissions()) {
            Log.e(TAG, "Missing Bluetooth permissions")
            return false
        }
        if (bluetoothAdapter?.isEnabled != true) {
            Log.e(TAG, "Bluetooth is not enabled")
            return false
        }
        val newRun = synchronized(lock) {
            if (run != null) return true
            CoroutineScope(
                connectionScope.coroutineContext + SupervisorJob(connectionScope.coroutineContext[Job])
            ).also { run = it }
        }
        newRun.launch {
            openServer(newRun)
            advertise()
        }
        return true
    }

    /**
     * Stop advertising and close the GATT server, disconnecting everyone on it.
     */
    fun stop() {
        val server = synchronized(lock) {
            run?.cancel() // also stops advertising
            run = null
            gattServer.also { gattServer = null }
        } ?: return

        // Cancel active server connections synchronously so callers can safely clear tracker
        // state immediately after stop() returns.
        connectionTracker.getServerConnections().forEach { connection ->
            try { server.cancelConnection(connection.device) } catch (_: Exception) { }
        }
        closeServer(server)
        Log.i(TAG, "GATT server stopped")
    }

    private fun closeServer(server: BluetoothGattServer) {
        try {
            server.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing GATT server: ${e.message}")
        }
    }

    private fun retryDelay(attempt: Int): Long = (RETRY_BASE_MS * attempt).coerceAtMost(MAX_RETRY_DELAY_MS)

    /**
     * Get GATT server instance
     */
    fun getGattServer(): BluetoothGattServer? = gattServer
    
    /**
     * Get characteristic instance
     */
    fun getCharacteristic(): BluetoothGattCharacteristic? = characteristic
    
    /**
     * Open the GATT server of [run], retrying while the stack is not ready to give one.
     */
    private suspend fun openServer(run: CoroutineScope) {
        delay(SERVER_SETTLE_MS)
        var attempt = 0
        while (!tryOpenServer(run)) {
            val delayMs = retryDelay(++attempt)
            Log.w(TAG, "GATT server not available; retrying in ${delayMs}ms")
            delay(delayMs)
        }
    }

    @Suppress("DEPRECATION")
    private fun tryOpenServer(run: CoroutineScope): Boolean {
        val serverCallback = object : BluetoothGattServerCallback() {
            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                if (!run.isActive) return

                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        Log.i(TAG, "Connected to ${device.address} (server)")
                        val linkID = UUID.randomUUID().toString()

                        // Get best available RSSI (scan RSSI for server connections)
                        val rssi = connectionTracker.getBestRSSI(device.address) ?: Int.MIN_VALUE

                        val deviceConn = BluetoothConnectionTracker.DeviceConnection(
                            device = device,
                            rssi = rssi,
                            role = BluetoothConnectionTracker.ConnectionRole.SERVER,
                            linkID = linkID
                        )
                        connectionTracker.addDeviceConnection(device.address, deviceConn)?.let {
                            delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
                        }
                        if (!run.isActive) {
                            // Stopped meanwhile: the cleanup may already have passed this link by.
                            connectionTracker.removeDeviceConnectionIfCurrent(device.address, linkID)
                            return
                        }
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                            runCatching { bluetoothAdapter?.isLe2MPhySupported == true }.getOrDefault(false)
                        ) {
                            runCatching {
                                gattServer?.setPreferredPhy(
                                    device,
                                    BluetoothDevice.PHY_LE_2M_MASK,
                                    BluetoothDevice.PHY_LE_2M_MASK,
                                    BluetoothDevice.PHY_OPTION_NO_PREFERRED
                                )
                            }
                        }

                        run.launch {
                            delay(1000)
                            if (connectionTracker.isLinkCurrent(device.address, linkID)) {
                                delegate?.onDeviceConnected(device, linkID, isClient = false)
                            }
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        Log.i(TAG, "Disconnected from ${device.address} (server)")
                        val removed = connectionTracker.removeServerConnection(device.address)
                        // Notify delegate about device disconnection using ONLY this link's observed peer
                        delegate?.onDeviceDisconnected(device, removed?.linkID, removed?.observedPeerID)
                    }
                }
            }
            
            override fun onServiceAdded(status: Int, service: BluetoothGattService) {
                if (!run.isActive) return

                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Log.e(TAG, "Server: Failed to add service: ${service.uuid}, status: $status")
                }
            }
            
            override fun onCharacteristicWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                characteristic: BluetoothGattCharacteristic,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray
            ) {
                if (!run.isActive) return

                if (characteristic.uuid == AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID) {
                    val linkID = connectionTracker.getServerLinkID(device.address)
                    if (linkID == null) {
                        Log.d(TAG, "Server: Dropping packet from stale connection ${device.address}")
                        if (responseNeeded) {
                            gattServer?.sendResponse(
                                device,
                                requestId,
                                BluetoothGatt.GATT_FAILURE,
                                0,
                                null
                            )
                        }
                        return
                    }
                    val packet = BitchatPacket.fromBinaryData(value)
                    if (packet != null) {
                        val peerID = packet.senderID.toHexString(8)
                        delegate?.onPacketReceived(packet, peerID, device, linkID)
                    } else {
                        Log.d(TAG, "Server: Failed to parse packet from ${device.address}, size: ${value.size} bytes")
                    }
                    
                    if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                    }
                }
            }
            
            override fun onDescriptorWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                descriptor: BluetoothGattDescriptor,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray
            ) {
                if (!run.isActive) return

                var linkID = connectionTracker.getServerLinkID(device.address)
                if (linkID == null) {
                    Log.d(TAG, "Server: Dropping descriptor write from stale connection ${device.address}")
                    if (responseNeeded) {
                        gattServer?.sendResponse(
                            device,
                            requestId,
                            BluetoothGatt.GATT_FAILURE,
                            0,
                            null
                        )
                    }
                    return
                }

                if (BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE.contentEquals(value)) {
                    // Subscribing again on the same radio link is what a restarted peer looks like.
                    if (connectionTracker.getDeviceConnection(device.address, linkID)?.isSubscribed == true) {
                        connectionTracker.renewServerConnection(device.address, subscribed = true)?.let {
                            delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
                        }
                        linkID = connectionTracker.getServerLinkID(device.address) ?: return
                    }
                    if (connectionTracker.setServerSubscribedIfCurrent(device.address, linkID, subscribed = true)) {
                        run.launch {
                            delay(100)
                            if (connectionTracker.isLinkCurrent(device.address, linkID)) {
                                delegate?.onDeviceConnected(device, linkID, isClient = false)
                            }
                        }
                    }
                } else if (BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE.contentEquals(value)) {
                    if (connectionTracker.setServerSubscribedIfCurrent(device.address, linkID, subscribed = false)) {
                        delegate?.onServerLinkUnsubscribed(device.address, linkID)
                    }
                }

                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                }
            }

            override fun onNotificationSent(device: BluetoothDevice, status: Int) {
                if (!run.isActive) return
                delegate?.onGattServerNotificationComplete(
                    device.address,
                    connectionTracker.getServerLinkID(device.address),
                    status
                )
            }
        }
        
        val server = try {
            bluetoothManager.openGattServer(context, serverCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Could not open GATT server: ${e.message}")
            null
        } ?: return false

        val meshCharacteristic = BluetoothGattCharacteristic(
            AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or 
            BluetoothGattCharacteristic.PROPERTY_WRITE or 
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ or 
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        meshCharacteristic.addDescriptor(
            BluetoothGattDescriptor(
                AppConstants.Mesh.Gatt.DESCRIPTOR_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        val service = BluetoothGattService(AppConstants.Mesh.Gatt.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(meshCharacteristic)

        val opened = synchronized(lock) {
            if (run.isActive) {
                characteristic = meshCharacteristic
                gattServer = server
            }
            run.isActive
        }
        if (!opened) {
            // Stopped while the stack was opening it, so stop() could not see it.
            closeServer(server)
            return true
        }
        server.addService(service)
        Log.i(TAG, "GATT server setup complete")
        return true
    }

    /**
     * Advertise until cancelled, starting over whenever the power mode asks for other settings.
     *
     * Android keeps one advertisement per callback, and only that callback can stop it. A single
     * coroutine therefore owns the current one and always stops it before the next can start:
     * a forgotten advertisement would lead peers to us at a second address, even with the mesh off.
     */
    private suspend fun advertise() {
        powerManager.profile.map { it.mode }.distinctUntilChanged().collectLatest { mode ->
            delay(ADVERTISE_SETTLE_MS)
            var attempt = 0
            while (advertiseUntilFailure(mode)) {
                val delayMs = retryDelay(++attempt)
                Log.w(TAG, "Retrying advertising in ${delayMs}ms (attempt $attempt)")
                delay(delayMs)
            }
        }
    }

    /**
     * Advertise until the stack refuses or the caller is cancelled. Returns whether to try again.
     */
    private suspend fun advertiseUntilFailure(mode: PowerManager.PowerMode): Boolean {
        if (bluetoothAdapter == null) {
            Log.w(TAG, "Not advertising: not available on this device")
            return false
        }
        // We only need one advertising instance; the multiple-advertisement flag is not
        // a reason to reject a usable advertiser on single-slot hardware.
        val advertiser = bluetoothAdapter.bluetoothLeAdvertiser
        if (advertiser == null) {
            // While Bluetooth is not ready, Android also says advertising is not supported.
            if (bluetoothAdapter.isEnabled && !bluetoothAdapter.isMultipleAdvertisementSupported) {
                Log.w(TAG, "Not advertising: not available on this device")
                return false
            }
            return true
        }

        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID))
            .setIncludeTxPowerLevel(false)
            .setIncludeDeviceName(false)
            .build()
            
        // Add stable identity (first 8 bytes of peerID) to Scan Response
        // This allows scanners to deduplicate devices even if MAC address rotates
        val peerIDBytes = try {
            myPeerID.chunked(2).map { it.toInt(16).toByte() }.toByteArray().take(8).toByteArray()
        } catch (e: Exception) {
            ByteArray(0)
        }
        
        val scanResponse = AdvertiseData.Builder()
            .addServiceData(ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID), peerIDBytes)
            .setIncludeTxPowerLevel(false)
            .setIncludeDeviceName(false)
            .build()

        val failure = CompletableDeferred<Int>()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.i(TAG, "Advertising started (power mode: $mode)")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.e(TAG, "Advertising failed: $errorCode")
                failure.complete(errorCode)
            }
        }

        return try {
            advertiser.startAdvertising(powerManager.getAdvertiseSettings(), data, scanResponse, callback)
            when (failure.await()) {
                AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE,
                AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> false
                else -> true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Log.e(TAG, "Not allowed to advertise: ${e.message}")
            false
        } catch (e: Exception) {
            Log.w(TAG, "Could not start advertising: ${e.message}")
            true
        } finally {
            try {
                advertiser.stopAdvertising(callback)
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping advertising: ${e.message}")
            }
        }
    }
}
