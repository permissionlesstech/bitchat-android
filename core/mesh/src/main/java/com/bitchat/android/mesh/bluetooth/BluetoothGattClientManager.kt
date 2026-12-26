package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.diagnostics.DebugScanResult

/**
 * Manages GATT client operations, scanning, and client-side connections.
 *
 * Everything between [start] and [stop] belongs to one run. Work and callbacks of an ended run do
 * nothing, so nothing left over from it can touch the next one.
 */
class BluetoothGattClientManager(
    private val context: Context,
    private val connectionScope: CoroutineScope,
    private val connectionTracker: BluetoothConnectionTracker,
    private val permissionManager: BluetoothPermissionManager,
    private val powerManager: PowerManager,
    private val delegate: BluetoothConnectionManagerDelegate?
) {
    
    companion object {
        private const val TAG = "BluetoothGattClientManager"
    }
    
    // Core Bluetooth components
    private val bluetoothManager: BluetoothManager = 
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    private val attempts = BluetoothConnectAttempts()
    private val scanner = BluetoothMeshScanner(
        bluetoothAdapter, connectionTracker, permissionManager, powerManager, { run }, ::onPeerHeard
    )

    /**
     * Public: Connect to a device by MAC address (for debug UI / test hooks)
     */
    fun connectToAddress(deviceAddress: String): Boolean {
        if (run?.isActive != true || !permissionManager.hasBluetoothPermissions()) {
            Log.d(TAG, "connectToAddress skipped: BLE client not running or missing permissions")
            return false
        }
        if (connectionTracker.hasClientConnection(deviceAddress)) {
            Log.d(TAG, "connectToAddress skipped: client already connected to $deviceAddress")
            return true
        }
        if (attempts.isConnecting(deviceAddress, peerID = null)) {
            Log.d(TAG, "connectToAddress skipped: client connection already in flight for $deviceAddress")
            return true
        }
        val device = bluetoothAdapter?.getRemoteDevice(deviceAddress)
        return if (device != null) {
            if (!connectionTracker.addPendingConnection(deviceAddress)) {
                Log.d(TAG, "connectToAddress rejected: retry backoff active for $deviceAddress")
                return false
            }
            val rssi = connectionTracker.getBestRSSI(deviceAddress) ?: -50
            connectToDevice(device, rssi)
            true
        } else {
            Log.w(TAG, "connectToAddress: No device for $deviceAddress")
            false
        }
    }

    // The current run, or null when stopped.
    @Volatile private var run: CoroutineScope? = null

    /**
     * Scan and connect to peers until [stop]. Does nothing when already running.
     */
    fun start(): Boolean {
        if (run?.isActive == true) return true
        if (!permissionManager.hasBluetoothPermissions()) {
            Log.e(TAG, "Missing Bluetooth permissions")
            return false
        }
        if (bluetoothAdapter?.isEnabled != true) {
            Log.e(TAG, "Bluetooth is not enabled")
            return false
        }

        val newRun = CoroutineScope(
            connectionScope.coroutineContext + SupervisorJob(connectionScope.coroutineContext[Job])
        )
        run = newRun
        newRun.launch {
            powerManager.profile.map { it.mode to it.ble }.distinctUntilChanged()
                .collectLatest { (_, schedule) -> scanner.scan(schedule) }
        }
        return true
    }

    /**
     * Stop scanning and give up every connection attempt. Established links stay in the tracker
     * for the caller to close.
     */
    fun stop() {
        val ended = run ?: return
        run = null
        ended.cancel()
        onScanStateChanged(false)

        attempts.abandonAll()
        Log.i(TAG, "GATT client manager stopped")
    }

    /**
     * Pause active BLE scanning while live media is flowing over existing links so the radio
     * does not preempt GATT writes/notifications; resume scanning as soon as live media ends.
     */
    fun setLiveMediaBoost(active: Boolean) = scanner.setLiveMediaBoost(active)

    /**
     * Handle scan state changes from power manager
     */
    fun onScanStateChanged(shouldScan: Boolean) = scanner.onScanStateChanged(shouldScan)

    /**
     * Handle a peer the scan heard and initiate connection if appropriate
     */
    private fun onPeerHeard(device: BluetoothDevice, rssi: Int, peerID: String?) {
        val deviceAddress = device.address

        if (peerID != null) {
            if (connectionTracker.isPeerConnected(peerID)) {
                 return
            }
        }

        // Store RSSI from scan results for later use (especially for server connections)
        connectionTracker.updateScanRSSI(deviceAddress, rssi)

        // Publish scan result to debug UI buffer only when the debug sheet is visible.
        // Avoids device.name Binder IPC and list copying on thousands of background scan hits.
        val dbg = try { DebugSettingsManager.getInstance() } catch (_: Exception) { null }
        if (dbg?.debugSheetVisible?.value == true) {
            try {
                dbg.addScanResult(
                    DebugScanResult(
                        deviceName = device.name,
                        deviceAddress = deviceAddress,
                        rssi = rssi,
                        peerID = peerID
                    )
                )
            } catch (_: Exception) { }
        }

        // Power-aware RSSI filtering
        if (rssi < powerManager.getRSSIThreshold()) {
            return
        }
        
        // One attempt per peer: a second one to another of its addresses would double every packet.
        if (attempts.isConnecting(deviceAddress, peerID)) {
            return
        }

        // Avoid initiating new GATT connections while live media is saturating existing links.
        if (scanner.isPausedForLiveMedia) return

        // Check if already connected via a usable link (client or subscribed server)
        if (connectionTracker.hasUsableConnection(deviceAddress)) {
            return
        }
        
        // Check if connection attempt is allowed
        if (!connectionTracker.isConnectionAttemptAllowed(deviceAddress)) {
            return
        }
        
        // Check if connection limit is reached
        val maxOverall = dbg?.maxConnectionsOverall?.value ?: powerManager.getMaxConnections()
        val maxClient = dbg?.maxClientConnections?.value ?: maxOverall

        if (!connectionTracker.canConnectAsClient(maxOverall, maxClient)) {
            return
        }
        
        // Add pending connection and start connection
        if (connectionTracker.addPendingConnection(deviceAddress)) {
            connectToDevice(device, rssi, peerID)
        }
    }
    
    /**
     * Connect to a device as GATT client
     */
    private fun connectToDevice(device: BluetoothDevice, rssi: Int, peerID: String? = null) {
        val run = run ?: return
        if (!permissionManager.hasBluetoothPermissions()) return

        val deviceAddress = device.address
        val attempt = attempts.beginAttempt(deviceAddress, peerID) ?: return
        Log.d(TAG, "Connecting to bitchat device: $deviceAddress (peerID: $peerID)")

        val gattCallback = BluetoothGattClientCallback(
            device, rssi, run, connectionScope, attempt, attempts, connectionTracker, bluetoothAdapter, delegate
        )

        try {
            val gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) {
                Log.e(TAG, "connectGatt returned null for $deviceAddress")
                attempts.endAttempt(attempt)
                return
            }
            attempts.setGatt(attempt, gatt)
            if (!run.isActive) {
                // Stopped meanwhile, when stop() could not see it yet.
                attempts.endAttempt(attempt)
                attempts.abandon(gatt)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Client: Exception connecting to $deviceAddress: ${e.message}")
            attempts.endAttempt(attempt)
        }
    }
}
