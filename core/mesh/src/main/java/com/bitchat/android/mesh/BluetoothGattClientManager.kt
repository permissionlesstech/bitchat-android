package com.bitchat.android.mesh

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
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
        private const val SUBSCRIBE_ATTEMPTS = 20
        private const val SUBSCRIBE_RETRY_MS = 50L
        private const val LINK_SETUP_TIMEOUT_MS = 20_000L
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
    @Suppress("DEPRECATION")
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun connectToDevice(device: BluetoothDevice, rssi: Int, peerID: String? = null) {
        val run = run ?: return
        if (!permissionManager.hasBluetoothPermissions()) return

        val deviceAddress = device.address
        val attempt = attempts.beginAttempt(deviceAddress, peerID) ?: return
        Log.d(TAG, "Connecting to bitchat device: $deviceAddress (peerID: $peerID)")

        val mtuConfigured = AtomicBoolean(false)
        val disconnected = AtomicBoolean(false)

        val gattCallback = object : BluetoothGattCallback() {
            // Changes when the peer starts over on the same radio link.
            @Volatile private var linkID = UUID.randomUUID().toString()

            /** Registers the current link, in place of one that it follows, and looks for the mesh. */
            private fun openLink(gatt: BluetoothGatt) {
                val deviceConn = BluetoothConnectionTracker.DeviceConnection(
                    device = gatt.device,
                    gatt = gatt,
                    rssi = rssi,
                    role = BluetoothConnectionTracker.ConnectionRole.CLIENT,
                    peerID = peerID, // Store the peerID discovered during scan
                    linkID = linkID
                )
                connectionTracker.addDeviceConnection(deviceAddress, deviceConn)?.let {
                    delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
                }
                if (disconnected.get() || !run.isActive) {
                    // Ended meanwhile: the cleanup may already have passed this link by.
                    connectionTracker.removeDeviceConnectionIfCurrent(deviceAddress, linkID)
                        ?.let { connectionTracker.closeClientConnections(listOf(it)) }
                    return
                }
                gatt.discoverServices()
            }

            /** A link that never becomes ready would keep us from trying this peer again. */
            private fun limitSetupTime(gatt: BluetoothGatt) {
                val link = linkID
                run.launch {
                    delay(LINK_SETUP_TIMEOUT_MS)
                    val ready = connectionTracker.getDeviceConnection(deviceAddress, link)?.isReady == true
                    if (!ready && link == linkID && !disconnected.get()) {
                        Log.w(TAG, "Client: $deviceAddress did not become ready in time; disconnecting")
                        gatt.disconnect()
                    }
                }
            }

            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    attempt.connected = true
                    limitSetupTime(gatt)
                    // Request a larger MTU. Must be done before any data transfer.
                    run.launch {
                        delay(200) // A small delay can improve reliability of MTU request.
                        if (!disconnected.get() && !mtuConfigured.get()) {
                            try {
                                gatt.requestMtu(517)
                            } catch (e: Exception) {
                                Log.w(TAG, "Error requesting MTU for $deviceAddress: ${e.message}")
                                attempts.endAttempt(attempt)
                                try { gatt.disconnect() } catch (_: Exception) { }
                            }
                        }
                        if (LiveMediaLinkBoost.isActive && !disconnected.get()) {
                            delay(300)
                            if (!disconnected.get()) {
                                runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                            }
                        }
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    disconnected.set(true)
                    attempts.endAttempt(attempt)
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        Log.w(TAG, "Disconnected from $deviceAddress with error status $status (client)")
                    } else {
                        Log.i(TAG, "Disconnected from $deviceAddress (client)")
                    }
                    // Once the run has ended, its links have already been removed and reported.
                    if (run.isActive) {
                        // Capture ONLY this link's observed peer atomically on removal so a stale or
                        // failed client link cannot report a live server link's peer as disconnected.
                        val removed = connectionTracker.removeDeviceConnectionIfCurrent(deviceAddress, linkID)

                        // Notify higher layers about device disconnection to update direct flags
                        delegate?.onDeviceDisconnected(gatt.device, linkID, removed?.observedPeerID)
                    }

                    connectionScope.launch(start = CoroutineStart.ATOMIC) {
                        try {
                            delay(500) // CLEANUP_DELAY
                        } finally {
                            try {
                                gatt.close()
                            } catch (e: Exception) {
                                Log.w(TAG, "Error closing GATT: ${e.message}")
                            }
                        }
                    }
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                if (disconnected.get() || !run.isActive) return
                val deviceAddress = gatt.device.address

                if (status == BluetoothGatt.GATT_SUCCESS) {
                    // Android can fire onMtuChanged twice on a shared BLE ACL (cached MTU + explicit
                    // requestMtu). Register the link and start service discovery only once per GATT.
                    if (!mtuConfigured.compareAndSet(false, true)) {
                        Log.d(TAG, "Ignoring duplicate onMtuChanged for $deviceAddress (mtu=$mtu)")
                        return
                    }
                    // Keep pendingConnections armed until onServicesDiscovered succeeds so
                    // immediate service-discovery failures still honor retry backoff.
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                        runCatching { bluetoothAdapter?.isLe2MPhySupported == true }.getOrDefault(false)
                    ) {
                        runCatching {
                            gatt.setPreferredPhy(
                                BluetoothDevice.PHY_LE_2M_MASK,
                                BluetoothDevice.PHY_LE_2M_MASK,
                                BluetoothDevice.PHY_OPTION_NO_PREFERRED
                            )
                        }
                    }
                    // Start service discovery only AFTER MTU is set.
                    openLink(gatt)
                } else {
                    Log.w(TAG, "MTU negotiation failed for $deviceAddress with status: $status. Disconnecting.")
                    attempts.endAttempt(attempt)
                    gatt.disconnect()
                }
            }

            /**
             * The peer's services changed while the radio link stayed up, as when it restarts its
             * mesh. Its new server has no subscription from us and may have lost its encryption
             * sessions, so what we knew and queued for the old one no longer holds: this is a new
             * link. If the peer has gone, discovery ends it.
             *
             * The same goes for the peer's own link to us on this radio link. Its subscription went
             * with the old app; a peer that did not restart can still write there, and hears us
             * through this link.
             */
            override fun onServiceChanged(gatt: BluetoothGatt) {
                if (disconnected.get() || !run.isActive) return
                // Nothing to replace before the first discovery, or once we are disconnecting.
                if (!connectionTracker.isLinkCurrent(deviceAddress, linkID)) return
                Log.i(TAG, "Services of $deviceAddress changed; discovering them again")
                connectionTracker.renewServerConnection(deviceAddress, subscribed = false)?.let {
                    delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
                }
                linkID = UUID.randomUUID().toString()
                openLink(gatt)
                limitSetupTime(gatt)
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (disconnected.get() || !run.isActive) return
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val service = gatt.getService(AppConstants.Mesh.Gatt.SERVICE_UUID)
                    if (service != null) {
                        val characteristic = service.getCharacteristic(AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID)
                        if (characteristic != null) {
                            if (!connectionTracker.updateDeviceConnectionIfCurrent(
                                    deviceAddress,
                                    linkID
                                ) { it.copy(characteristic = characteristic) }
                            ) {
                                attempts.endAttempt(attempt)
                                gatt.disconnect()
                                return
                            }

                            gatt.setCharacteristicNotification(characteristic, true)
                            val descriptor = characteristic.getDescriptor(AppConstants.Mesh.Gatt.DESCRIPTOR_UUID)
                            if (descriptor != null) {
                                attempts.endAttempt(attempt)
                                connectionTracker.removePendingConnection(deviceAddress)

                                val linkID = linkID
                                run.launch {
                                    if (!subscribe(gatt, descriptor)) {
                                        Log.w(TAG, "Client: Could not subscribe to $deviceAddress")
                                        gatt.disconnect()
                                        return@launch
                                    }
                                    delay(200)
                                    if (!disconnected.get() && connectionTracker.isLinkCurrent(deviceAddress, linkID)) {
                                        Log.i(TAG, "Connected to $deviceAddress (client)")
                                        delegate?.onDeviceConnected(device, linkID, isClient = true)
                                    }
                                }
                            } else {
                                Log.e(TAG, "Client: CCCD descriptor not found for $deviceAddress")
                                attempts.endAttempt(attempt)
                                gatt.disconnect()
                            }
                        } else {
                            Log.e(TAG, "Client: Required characteristic not found for $deviceAddress")
                            attempts.endAttempt(attempt)
                            gatt.disconnect()
                        }
                    } else {
                        Log.e(TAG, "Client: Required service not found for $deviceAddress")
                        attempts.endAttempt(attempt)
                        gatt.disconnect()
                    }
                } else {
                    Log.e(TAG, "Client: Service discovery failed with status $status for $deviceAddress")
                    attempts.endAttempt(attempt)
                    gatt.disconnect()
                }
            }
            
            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                if (disconnected.get() || !run.isActive) return
                val value = characteristic.value
                val packet = BitchatPacket.fromBinaryData(value)
                if (packet != null) {
                    val peerID = packet.senderID.toHexString(8)
                    delegate?.onPacketReceived(packet, peerID, gatt.device, linkID)
                } else {
                    Log.d(TAG, "Failed to parse packet from ${gatt.device.address}, size: ${value.size} bytes")
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                if (disconnected.get() || !run.isActive) return
                if (characteristic.uuid == AppConstants.Mesh.Gatt.CHARACTERISTIC_UUID) {
                    delegate?.onGattClientWriteComplete(gatt.device.address, linkID, status)
                }
            }
            
        }
        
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
    
    /**
     * Ask for notifications, waiting for our turn: the stack refuses while a packet is being written.
     */
    @Suppress("DEPRECATION")
    private suspend fun subscribe(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor): Boolean {
        repeat(SUBSCRIBE_ATTEMPTS) {
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            val accepted = try {
                gatt.writeDescriptor(descriptor)
            } catch (e: Exception) {
                // Android throws here, unlike elsewhere, when its Bluetooth service has died.
                Log.w(TAG, "Client: Error subscribing: ${e.message}")
                return false
            }
            if (accepted) return true
            delay(SUBSCRIBE_RETRY_MS)
        }
        return false
    }
}
