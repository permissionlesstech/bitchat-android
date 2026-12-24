package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.mesh.FragmentManager
import com.bitchat.android.mesh.TransferProgressManager
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Power-optimized Bluetooth connection manager with comprehensive memory management
 * Integrates with PowerManager for adaptive power consumption
 * Coordinates smaller, focused components for better maintainability
 */
class BluetoothConnectionManager internal constructor(
    private val context: Context, 
    private val myPeerID: String,
    private val fragmentManager: FragmentManager?,
    requireLocationPermission: Boolean,
    private val powerManager: PowerManager,
    dispatcher: CoroutineDispatcher,
) {
    constructor(
        context: Context,
        myPeerID: String,
        fragmentManager: FragmentManager? = null,
        requireLocationPermission: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S,
    ) : this(
        context,
        myPeerID,
        fragmentManager,
        requireLocationPermission,
        PowerManager.getInstance(context.applicationContext),
        Dispatchers.IO
    )

    companion object {
        private const val TAG = "BluetoothConnectionManager"
    }

    // Core Bluetooth components
    private val bluetoothManager: BluetoothManager = 
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    
    // Coroutines
    private val connectionScope = CoroutineScope(dispatcher + SupervisorJob())
    
    // Component managers
    private val permissionManager = BluetoothPermissionManager(context, requireLocation = requireLocationPermission)
    private val connectionTracker = BluetoothConnectionTracker(connectionScope, powerManager)
    private val packetBroadcaster = BluetoothPacketBroadcaster(
        connectionScope = connectionScope,
        connectionTracker = connectionTracker,
        fragmentManager = fragmentManager,
        myPeerID = myPeerID,
        onDeadLink = ::handleDeadLink
    )

    private fun handleDeadLink(deviceAddress: String, linkID: String) {
        val removed = connectionTracker.removeDeviceConnectionIfCurrent(deviceAddress, linkID) ?: return
        if (removed.isClient) {
            connectionTracker.closeClientConnections(listOf(removed))
        }
        componentDelegate.onDeviceDisconnected(removed.device, removed.linkID, removed.observedPeerID)
    }
    
    // Delegate for component managers to call back to main manager
    private val componentDelegate = object : BluetoothConnectionManagerDelegate {
        override fun onPacketReceived(
            packet: BitchatPacket,
            peerID: String,
            device: BluetoothDevice?,
            ingressLinkID: String
        ) {
            device?.let { bluetoothDevice ->
                // Get current RSSI for this device and update if available
                val currentRSSI = connectionTracker.getBestRSSI(bluetoothDevice.address)
                if (currentRSSI != null) {
                    delegate?.onRSSIUpdated(bluetoothDevice.address, currentRSSI)
                }
            }

            if (peerID == myPeerID) return // Ignore messages from self

            delegate?.onPacketReceived(packet, peerID, device, ingressLinkID)
        }
        
        override fun onDeviceConnected(device: BluetoothDevice, linkID: String?, isClient: Boolean) {
            // Trigger limit enforcement immediately upon any new connection
            enforceStrictLimits()
            delegate?.onDeviceConnected(device, linkID, isClient)
        }

        override fun onDeviceDisconnected(device: BluetoothDevice, linkID: String?, peerID: String?) {
            packetBroadcaster.onLinkDisconnected(device.address, linkID)
            delegate?.onDeviceDisconnected(device, linkID, peerID)
        }

        override fun onServerLinkUnsubscribed(deviceAddress: String, linkID: String) {
            packetBroadcaster.onServerLinkUnsubscribed(deviceAddress, linkID)
        }

        override fun onGattClientWriteComplete(deviceAddress: String, linkID: String, status: Int) {
            packetBroadcaster.onGattClientWriteComplete(deviceAddress, linkID, status)
        }

        override fun onGattServerNotificationComplete(deviceAddress: String, linkID: String?, status: Int) {
            packetBroadcaster.onGattServerNotificationComplete(deviceAddress, linkID, status)
        }
        
        override fun onRSSIUpdated(deviceAddress: String, rssi: Int) {
            delegate?.onRSSIUpdated(deviceAddress, rssi)
        }
    }
    
    private val serverManager = BluetoothGattServerManager(
        context, connectionScope, connectionTracker, permissionManager, powerManager, componentDelegate, myPeerID
    )
    private val clientManager = BluetoothGattClientManager(
        context, connectionScope, connectionTracker, permissionManager, powerManager, componentDelegate
    )
    
    private val settings = DebugSettingsManager.getInstance()

    // Delegate for callbacks
    var delegate: BluetoothConnectionManagerDelegate? = null

    private val reconciler = BluetoothMeshReconciler(
        context, connectionScope, bluetoothAdapter, settings, connectionTracker, serverManager, clientManager,
        onLinkDropped = { componentDelegate.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID) }
    )
    private val isActive: Boolean get() = reconciler.isActive

    init {
        connectionScope.launch {
            combine(
                settings.maxConnectionsOverall,
                settings.maxServerConnections,
                settings.maxClientConnections
            ) { _, _, _ -> }.collect { enforceStrictLimits() }
        }
    }

    // Read-only link & peer observation queries backed by connectionTracker
    fun observePeerIfCurrent(deviceAddress: String, linkID: String, peerID: String): Boolean =
        connectionTracker.observePeerIfCurrent(deviceAddress, linkID, peerID)

    fun isLinkCurrent(deviceAddress: String, linkID: String): Boolean =
        connectionTracker.isLinkCurrent(deviceAddress, linkID)

    fun getObservedPeerForLink(deviceAddress: String, linkID: String): String? =
        connectionTracker.getObservedPeerForLink(deviceAddress, linkID)

    fun getObservedPeerForAddress(deviceAddress: String): String? =
        connectionTracker.getObservedPeerForAddress(deviceAddress)

    fun hasObservedAddress(deviceAddress: String): Boolean =
        connectionTracker.hasObservedAddress(deviceAddress)

    fun hasObservedPeer(peerID: String): Boolean =
        connectionTracker.hasObservedPeer(peerID)

    fun getAddressForObservedPeer(peerID: String): String? =
        connectionTracker.getAddressForObservedPeer(peerID)

    fun getAddressPeerSnapshot(): Map<String, String> =
        connectionTracker.getAddressPeerSnapshot()

    /**
     * Centralized connection limit enforcement
     */
    private fun enforceStrictLimits() {
        if (!isActive) return
        
        try {
            val maxOverall = settings.maxConnectionsOverall.value
            val maxServer = settings.maxServerConnections.value
            val maxClient = settings.maxClientConnections.value
            
            // Get list of connections to evict to satisfy all constraints
            val toEvict = connectionTracker.getConnectionsToEvict(maxOverall, maxServer, maxClient)
            
            if (toEvict.isNotEmpty()) {
                Log.i(TAG, "Enforcing limits (max: $maxOverall, s: $maxServer, c: $maxClient) - evicting ${toEvict.size} connections")
                
                toEvict.forEach { conn ->
                    if (conn.isClient) {
                        try { conn.gatt?.disconnect() } catch (_: Exception) { }
                    } else {
                        serverManager.disconnectDevice(conn.device)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error enforcing limits: ${e.message}")
        }
    }
    
    /**
     * Ask for the Bluetooth mesh. It then runs whenever the phone's Bluetooth is on, until
     * [disableTransport] or [stopServices]. Returns false when it cannot run at all.
     */
    fun startServices(): Boolean {
        if (!settings.bleEnabled.value) {
            Log.i(TAG, "BLE transport disabled by debug settings; not starting Bluetooth services")
            disableTransport()
            return false
        }
        if (!permissionManager.hasBluetoothPermissions()) {
            Log.e(TAG, "Missing Bluetooth permissions")
            return false
        }
        if (bluetoothAdapter == null || !connectionScope.isActive) {
            Log.e(TAG, "Bluetooth is not available")
            return false
        }
        reconciler.turnOn()
        return true
    }

    /**
     * Disable BLE without cancelling this manager's coroutine scope, so it can be re-enabled.
     */
    fun disableTransport() {
        reconciler.turnOff()
    }
    
    /**
     * Stop all Bluetooth services with proper cleanup
     */
    fun stopServices() {
        reconciler.turnOff()
        connectionScope.launch {
            reconciler.shutDown()
            try { packetBroadcaster.shutdown() } catch (_: Exception) { }
            connectionScope.cancel()
            Log.i(TAG, "All Bluetooth services stopped")
        }
    }

    /**
     * Indicates whether this instance can be safely reused for a future start.
     * Returns false if its coroutine scope has been cancelled.
     */
    fun isReusable(): Boolean {
        return connectionScope.isActive
    }
    
    /** Requests high (or balanced) connection priority, 2M PHY, and pauses scan churn during live media. */
    @android.annotation.SuppressLint("MissingPermission")
    fun setLinkPriority(high: Boolean) {
        val priority = if (high) {
            android.bluetooth.BluetoothGatt.CONNECTION_PRIORITY_HIGH
        } else {
            android.bluetooth.BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        }
        val request2M = high && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            runCatching { bluetoothAdapter?.isLe2MPhySupported == true }.getOrDefault(false)
        connectionTracker.getClientConnections()
            .forEach { connection ->
                runCatching { connection.gatt?.requestConnectionPriority(priority) }
                if (request2M) {
                    runCatching {
                        connection.gatt?.setPreferredPhy(
                            android.bluetooth.BluetoothDevice.PHY_LE_2M_MASK,
                            android.bluetooth.BluetoothDevice.PHY_LE_2M_MASK,
                            android.bluetooth.BluetoothDevice.PHY_OPTION_NO_PREFERRED
                        )
                    }
                }
            }
        clientManager.setLiveMediaBoost(high)
    }

    /** Packet budget per second for BLE live video: scaled by 2M PHY and broadcast fan-out. */
    fun bleLivePacketBudget(isBroadcast: Boolean = false): Int {
        val supports2M = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            runCatching { bluetoothAdapter?.isLe2MPhySupported == true }.getOrDefault(false)
        val base = if (supports2M) 48 else 24
        if (!isBroadcast) return base
        val directPeers = connectionTracker.getAddressPeerSnapshot().values.distinct().size.coerceAtLeast(1)
        return (base / directPeers).coerceAtLeast(6)
    }

    /** Deepest per-link GATT send queue, in packets. */
    fun deepestLinkBacklog(): Int = packetBroadcaster.deepestLinkBacklog()

    /**
     * Broadcast packet to connected devices with connection limit enforcement
     * Automatically fragments large packets to fit within BLE MTU limits
     */
    fun broadcastPacket(routed: RoutedPacket): Boolean {
        if (!isActive) {
            routed.transferId?.let(TransferProgressManager::unsent)
            return false
        }

        return packetBroadcaster.broadcastPacket(
            routed,
            serverManager.getGattServer(),
            serverManager.getCharacteristic()
        )
    }

    suspend fun broadcastControlPacketAndAwaitAcceptance(routed: RoutedPacket): Boolean {
        if (!isActive) return false

        return packetBroadcaster.broadcastControlPacketAndAwaitAcceptance(
            routed,
            serverManager.getGattServer(),
            serverManager.getCharacteristic()
        )
    }

    fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean {
        if (!isActive) return false
        return packetBroadcaster.sendToPeer(
            peerID,
            routed,
            serverManager.getGattServer(),
            serverManager.getCharacteristic()
        )
    }

    fun cancelTransfer(transferId: String): Boolean {
        return packetBroadcaster.cancelTransfer(transferId)
    }

    /**
     * Send a packet directly to a specific peer, without broadcasting to others.
     */
    fun sendPacketToPeer(peerID: String, packet: BitchatPacket): Boolean {
        if (!isActive) return false
        return packetBroadcaster.sendPacketToPeer(
            RoutedPacket(packet),
            peerID,
            serverManager.getGattServer(),
            serverManager.getCharacteristic()
        )
    }

    /** [sendPacketToPeer] at a pace that leaves room for urgent traffic; returns once all is queued. */
    suspend fun sendBulkToPeer(peerID: String, packet: BitchatPacket): Boolean {
        if (!isActive) return false
        return packetBroadcaster.sendBulkToPeer(
            RoutedPacket(packet),
            peerID,
            serverManager.getGattServer(),
            serverManager.getCharacteristic()
        )
    }

    fun sendPacketToLink(deviceAddress: String, linkID: String, packet: BitchatPacket): Boolean {
        if (!isActive) return false
        return packetBroadcaster.sendPacketToLink(
            RoutedPacket(packet),
            deviceAddress,
            linkID,
            serverManager.getGattServer(),
            serverManager.getCharacteristic()
        )
    }
    

    // Inject nickname resolver for broadcaster logs
    fun setNicknameResolver(resolver: (String) -> String?) { packetBroadcaster.setNicknameResolver(resolver) }

    // Debug snapshots for connected devices
    fun getConnectedDeviceEntries(): List<Triple<String, Boolean, Int?>> {
        return try {
            connectionTracker.getAllConnections().map { dc ->
                val rssi = if (dc.rssi != Int.MIN_VALUE) dc.rssi else null
                Triple(dc.device.address, dc.isClient, rssi)
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Public: connect/disconnect helpers for debug UI
     */
    fun connectToAddress(address: String): Boolean {
        if (!isActive) return false
        return clientManager.connectToAddress(address)
    }

    fun disconnectAddress(address: String) {
        val removed = connectionTracker.removeAllConnectionsForAddress(address)
        removed.forEach { conn ->
            if (!conn.isClient) {
                serverManager.disconnectDevice(conn.device)
            }
        }
        connectionTracker.closeClientConnections(removed)
        removed.forEach { conn ->
            componentDelegate.onDeviceDisconnected(conn.device, conn.linkID, conn.observedPeerID)
        }
    }


    /**
     * Get connected device count
     */
    fun getConnectedDeviceCount(): Int = connectionTracker.getConnectedDeviceCount()
    
    /**
     * Get debug information including power management
     */
    fun getDebugInfo(): String {
        return buildString {
            appendLine("=== Bluetooth Connection Manager ===")
            appendLine("Bluetooth MAC Address: ${bluetoothAdapter?.address}")
            appendLine("Active: $isActive")
            appendLine("Bluetooth Enabled: ${bluetoothAdapter?.isEnabled}")
            appendLine("Has Permissions: ${permissionManager.hasBluetoothPermissions()}")
            appendLine("GATT Server Active: ${serverManager.getGattServer() != null}")
            appendLine()
            appendLine(powerManager.getPowerInfo())
            appendLine()
            appendLine(connectionTracker.getDebugInfo())
        }
    }
    
}
