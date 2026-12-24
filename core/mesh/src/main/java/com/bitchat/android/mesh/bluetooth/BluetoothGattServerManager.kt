package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
    powerManager: PowerManager,
    private val delegate: BluetoothConnectionManagerDelegate?,
    myPeerID: String
) {
    
    companion object {
        private const val TAG = "BluetoothGattServerManager"
        private const val SERVER_SETTLE_MS = 100L     // lets the stack release a previous server
        private const val RETRY_BASE_MS = 3_000L      // backoff step for transient failures
        private const val MAX_RETRY_DELAY_MS = 30_000L
    }
    
    // Core Bluetooth components
    private val bluetoothManager: BluetoothManager = 
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    private val advertiser = BluetoothMeshAdvertiser(bluetoothAdapter, powerManager, myPeerID, ::retryDelay)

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
            advertiser.advertise()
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

    private fun tryOpenServer(run: CoroutineScope): Boolean {
        val serverCallback =
            BluetoothMeshServerCallback(run, connectionTracker, bluetoothAdapter, delegate, gattServer = { gattServer })

        val server = try {
            bluetoothManager.openGattServer(context, serverCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Could not open GATT server: ${e.message}")
            null
        } ?: return false

        val meshCharacteristic = createMeshCharacteristic()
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

    private fun createMeshCharacteristic(): BluetoothGattCharacteristic {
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
        return meshCharacteristic
    }
}
