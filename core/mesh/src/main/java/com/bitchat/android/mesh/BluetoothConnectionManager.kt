package com.bitchat.android.mesh

import android.bluetooth.*
import android.content.Context
import android.os.Build
import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/**
 * Power-optimized Bluetooth connection manager with comprehensive memory management
 * Integrates with PowerManager for adaptive power consumption
 * Coordinates smaller, focused components for better maintainability
 *
 * [startServices] and [disableTransport] only say whether Bluetooth mesh is wanted. One coroutine
 * compares that, the phone's Bluetooth and the settings with what is running, and is the only
 * place where server and client start and stop. So a change can neither be missed nor overtake
 * another, whatever caused it and however quickly the next one follows.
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
        private const val LINK_PRIORITY_FIRST_REPEAT_MS = 1_000L
        private const val LINK_PRIORITY_SECOND_REPEAT_MS = 2_000L
        private const val LINK_PRIORITY_REPEAT_MS = 10_000L
    }

    /** One time that Bluetooth mesh was asked for, on one time that the phone's Bluetooth was on. */
    private data class Run(val request: Long, val adapterSession: Long)

    /** What should be running. No [run] means nothing. */
    private data class Target(val run: Run?, val server: Boolean, val client: Boolean)
    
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
    private val componentDelegate: BluetoothConnectionManagerDelegate = object : BluetoothConnectionManagerDelegate {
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
            // Whoever connected to us hears nothing until they subscribed, which is told separately.
            val isSubscribed = linkID?.let { connectionTracker.getDeviceConnection(device.address, it) }
                ?.isSubscribed == true
            if (isClient || isSubscribed) MeshGroupTraffic.handler?.onLinkReady()
        }

        override fun onDeviceDisconnected(device: BluetoothDevice, linkID: String?, peerID: String?) {
            if (linkID != null) {
                clientManager.closePhy(linkID, device.address, null)
                serverManager.onLinkRemoved(device, linkID)
            }
            packetBroadcaster.onLinkDisconnected(device.address, linkID)
            delegate?.onDeviceDisconnected(device, linkID, peerID)
        }

        override fun onServerLinkUnsubscribed(deviceAddress: String, linkID: String) {
            packetBroadcaster.onServerLinkUnsubscribed(deviceAddress, linkID)
        }

        override fun onGattClientWriteComplete(deviceAddress: String, linkID: String, status: Int) {
            BleLinkDiagnostics.onSendComplete(deviceAddress, linkID, status == BluetoothGatt.GATT_SUCCESS)
            clientManager.onSendResult(linkID, status == BluetoothGatt.GATT_SUCCESS)
            packetBroadcaster.onGattClientWriteComplete(deviceAddress, linkID, status)
        }

        override fun onGattServerNotificationComplete(deviceAddress: String, linkID: String?, status: Int) {
            BleLinkDiagnostics.onSendComplete(deviceAddress, linkID, status == BluetoothGatt.GATT_SUCCESS)
            if (linkID != null) serverManager.onSendResult(linkID, status == BluetoothGatt.GATT_SUCCESS)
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

    // The latest request to run, or null while the mesh is not wanted.
    private val request = MutableStateFlow<Long?>(null)
    private val requestCount = AtomicLong()

    // What is running, written only by the reconciler.
    @Volatile private var activeRun: Run? = null

    private val isActive: Boolean
        get() = activeRun.let { it != null && it.request == request.value } && settings.bleEnabled.value
    
    // Delegate for callbacks
    var delegate: BluetoothConnectionManagerDelegate? = null
    
    // Read-only link & peer observation queries backed by connectionTracker
    fun observePeerIfCurrent(deviceAddress: String, linkID: String, peerID: String): Boolean =
        connectionTracker.observePeerIfCurrent(deviceAddress, linkID, peerID).also {
            if (it) BleLinkDiagnostics.onLinkPeer(linkID, peerID)
        }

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

    init {
        serverManager.isOwnOutgoing = clientManager::hasOutgoingLink
        serverManager.outgoingLinkRssi = clientManager::outgoingSmoothedRssi
        connectionScope.launch {
            var previous = settings.bleLongRangeMode.value
            settings.bleLongRangeMode.collect { mode ->
                BleLinkDiagnostics.setMode(mode)
                if (mode != previous) {
                    BleLinkDiagnostics.resetExtendedScanRejection()
                    reapplyLongRangePhy()
                    previous = mode
                }
            }
        }
        connectionScope.launch {
            var previous = settings.bleCodedCoding.value
            settings.bleCodedCoding.collect { coding ->
                BleLinkDiagnostics.setCoding(coding)
                if (coding != previous && settings.bleLongRangeMode.value != BleLongRangeMode.OFF) reapplyLongRangePhy()
                previous = coding
            }
        }
    }

    fun reapplyLongRangePhy() {
        if (!isActive) return
        serverManager.applyLinkPhyPolicy()
        clientManager.applyLinkPhyPolicy(recodeCodedLinks = true)
    }

    private val reconciler: Job = connectionScope.launch {
        targets().distinctUntilChanged().conflate().collect { target ->
            try {
                reconcile(target)
            } catch (e: Exception) {
                Log.e(TAG, "Could not apply Bluetooth state: ${e.message}", e)
            }
        }
    }

    init {
        connectionScope.launch {
            combine(
                settings.maxConnectionsOverall,
                settings.maxServerConnections,
                settings.maxClientConnections
            ) { _, _, _ -> }.collect { enforceStrictLimits() }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun targets(): Flow<Target> = request.flatMapLatest { request ->
        val stopped = Target(run = null, server = false, client = false)
        if (request == null || bluetoothAdapter == null) return@flatMapLatest flowOf(stopped)
        combine(
            bluetoothAdapter.states(context),
            settings.bleEnabled,
            settings.gattServerEnabled,
            settings.gattClientEnabled
        ) { adapter, bleEnabled, server, client ->
            if (adapter.isOn && bleEnabled) Target(Run(request, adapter.session), server, client) else stopped
        }
    }

    private fun reconcile(target: Target) {
        if (activeRun != target.run) {
            stopEverything()
            if (target.run != null) {
                connectionTracker.start()
                activeRun = target.run
            }
            Log.i(TAG, if (target.run != null) "Bluetooth mesh started" else "Bluetooth mesh stopped")
        }
        if (target.server) serverManager.start() else stopServer()
        if (target.client) clientManager.start() else stopClient()
    }

    private fun stopEverything() {
        activeRun = null
        stopClient()
        stopServer()
        connectionTracker.stop()
    }

    private fun stopServer() {
        serverManager.stop()
        dropLinks(BluetoothConnectionTracker.ConnectionRole.SERVER)
    }

    private fun stopClient() {
        clientManager.stop()
        dropLinks(BluetoothConnectionTracker.ConnectionRole.CLIENT)
    }

    /** Close our links in [role] and report each one, as Android no longer will. */
    private fun dropLinks(role: BluetoothConnectionTracker.ConnectionRole) {
        val dropped = connectionTracker.removeConnections(role)
        connectionTracker.closeClientConnections(dropped)
        dropped.forEach { componentDelegate.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID) }
    }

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
        // Asking again for what already runs changes nothing.
        request.compareAndSet(null, requestCount.incrementAndGet())
        return true
    }

    /**
     * Disable BLE without cancelling this manager's coroutine scope, so it can be re-enabled.
     */
    fun disableTransport() {
        request.value = null
    }
    
    /**
     * Stop all Bluetooth services with proper cleanup
     */
    fun stopServices() {
        request.value = null
        connectionScope.launch {
            reconciler.cancelAndJoin()
            stopEverything()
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
    
    private var linkPriorityJob: kotlinx.coroutines.Job? = null

    /**
     * Requests high (or balanced) connection priority and 2M PHY on the links that carry live
     * media, and pauses scan churn meanwhile. A priority request is sometimes refused or lost,
     * and links come and go, so it is repeated while the media flows.
     */
    @Synchronized
    fun setLinkPriority(high: Boolean) {
        linkPriorityJob?.cancel()
        linkPriorityJob = null
        applyLinkPriority(high, repeat = false)
        clientManager.setLiveMediaBoost(high)
        if (!high) return
        linkPriorityJob = connectionScope.launch {
            delay(LINK_PRIORITY_FIRST_REPEAT_MS)
            applyLinkPriority(high = true, repeat = true)
            delay(LINK_PRIORITY_SECOND_REPEAT_MS)
            applyLinkPriority(high = true, repeat = true)
            while (isActive) {
                delay(LINK_PRIORITY_REPEAT_MS)
                applyLinkPriority(high = true, repeat = true)
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun applyLinkPriority(high: Boolean, repeat: Boolean) {
        if (high && !LiveMediaLinkBoost.isActive) return
        val request2M = high && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            runCatching { bluetoothAdapter?.isLe2MPhySupported == true }.getOrDefault(false)
        val wanted = LiveMediaLinkBoost.targets()
        // A named peer without a direct link is reached through a neighbor: speed up every link.
        val directPeers = connectionTracker.getAddressPeerSnapshot().values.toSet()
        val everyLink = wanted == null || wanted.any { it !in directPeers }
        connectionTracker.getClientConnections().forEach { connection ->
            val peer = connection.observedPeerID
                ?: connectionTracker.getObservedPeerForAddress(connection.device.address)
            val fast = high && (everyLink || (peer != null && wanted != null && peer in wanted))
            if (!fast) {
                // Slowing a link down again is asked once; only the fast request is repeated.
                if (!repeat) {
                    runCatching {
                        connection.gatt?.requestConnectionPriority(
                            android.bluetooth.BluetoothGatt.CONNECTION_PRIORITY_BALANCED
                        )
                    }
                }
                return@forEach
            }
            runCatching {
                connection.gatt?.requestConnectionPriority(android.bluetooth.BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            }
            if (request2M && !repeat && settings.bleLongRangeMode.value == BleLongRangeMode.OFF) {
                runCatching {
                    connection.gatt?.setPreferredPhy(
                        android.bluetooth.BluetoothDevice.PHY_LE_2M_MASK,
                        android.bluetooth.BluetoothDevice.PHY_LE_2M_MASK,
                        android.bluetooth.BluetoothDevice.PHY_OPTION_NO_PREFERRED
                    )
                }
            }
        }
    }

    /**
     * Packets per second BLE live video may send before any viewer has reported how the link is
     * doing: scaled by 2M PHY and broadcast fan-out. Viewer reports move the rate from there.
     */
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

    /** Diagnostics: completed sends, their bytes, and live sends dropped as stale, since start. */
    fun sendCounters(): LongArray = packetBroadcaster.sendCounters()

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

    // Expose local adapter address for debug UI
    fun getLocalAdapterAddress(): String? = try { bluetoothAdapter?.address } catch (e: Exception) { null }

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

/**
 * Delegate interface for Bluetooth connection manager callbacks
 */
interface BluetoothConnectionManagerDelegate {
    fun onPacketReceived(
        packet: BitchatPacket,
        peerID: String,
        device: BluetoothDevice?,
        ingressLinkID: String
    )
    fun onDeviceConnected(device: BluetoothDevice, linkID: String? = null, isClient: Boolean = false)
    fun onDeviceDisconnected(device: BluetoothDevice, linkID: String?, peerID: String?)
    fun onServerLinkUnsubscribed(deviceAddress: String, linkID: String) = Unit
    fun onRSSIUpdated(deviceAddress: String, rssi: Int)
    fun onGattClientWriteComplete(deviceAddress: String, linkID: String, status: Int) = Unit
    fun onGattServerNotificationComplete(deviceAddress: String, linkID: String?, status: Int) = Unit
}
