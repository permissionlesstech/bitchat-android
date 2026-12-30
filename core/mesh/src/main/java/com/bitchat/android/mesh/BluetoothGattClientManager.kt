package com.bitchat.android.mesh

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.bitchat.android.diagnostics.DebugScanResult
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
        private const val RSSI_POLL_INTERVAL_MS = 5_000L        // connected-link RSSI sampling (local HCI read, no airtime)
        private const val CODED_RETRY_AFTER_MS = 20_000L        // MAX_RANGE: retry a refused/overridden Coded request once
        private const val MAX_CODED_REQUESTS_PER_LINK = 2
        private const val PHY_REREAD_DELAY_MS = 2_000L         // re-read PHY after an adaptive request
        private const val TAG = "BluetoothGattClientManager"
        // Self-healing scan recovery tuning
        private const val SCAN_RETRY_BASE_MS = 3_000L          // base backoff for transient scan failures
        private const val SCAN_MAX_RETRY_DELAY_MS = 30_000L    // cap on backoff delay
        private const val SCAN_WATCHDOG_INTERVAL_MS = 30_000L  // how often to verify the scanner is alive
        private const val SCAN_STALE_RESULT_MS = 120_000L      // force a scan restart if no results for this long
        private const val SUBSCRIBE_ATTEMPTS = 20
        private const val SUBSCRIBE_RETRY_MS = 50L
        private const val LINK_SETUP_TIMEOUT_MS = 20_000L
    }
    
    // Core Bluetooth components
    /** Per client link PHY bookkeeping; lives as long as the GATT connection. */
    private class ClientPhyState(
        val linkID: String,
        val gatt: BluetoothGatt,
        /** Scan RSSI when the connection was started (diagnostics only). */
        val initialRssi: Int?
    ) {
        /** Spaces out repeated requests when the remote ignores or refuses them. */
        val backoff = PhyRequestBackoff()
        val adaptive = AdaptivePhyController { BleAdaptiveSettings.current() }
        @Volatile var txPhy: Int = 0
        @Volatile var rxPhy: Int = 0
        @Volatile var codedRequests: Int = 0
        @Volatile var lastRequestAt: Long = 0L
        var rssiJob: Job? = null
        val isCoded: Boolean get() = txPhy == BluetoothDevice.PHY_LE_CODED && rxPhy == BluetoothDevice.PHY_LE_CODED
    }

    private val clientPhyStates = ConcurrentHashMap<String, ClientPhyState>()
    private fun longRangeMode(): BleLongRangeMode =
        try {
            DebugSettingsManager.getInstance().bleLongRangeMode.value
        } catch (_: Exception) {
            BleLongRangeMode.DEFAULT
        }

    private fun codedCoding(): BleCodedCoding =
        try {
            com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().bleCodedCoding.value
        } catch (_: Exception) {
            BleCodedCoding.DEFAULT
        }

    private fun capabilities(): BleRadioCapabilities =
        BleRadioCapabilities.detect(bluetoothAdapter).also { BleLinkDiagnostics.setCapabilities(it) }

    @Volatile private var extendedScan = false
    internal fun closePhy(id: String, address: String, status: Int?) {
        val state = clientPhyStates.remove(id) ?: return
        state.rssiJob?.cancel()
        BleLinkDiagnostics.onLinkClosed(id, address, status)
    }

    private val bluetoothManager: BluetoothManager = 
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    // Android hands out no scanner while Bluetooth is off, so never keep one.
    private val bleScanner: BluetoothLeScanner? get() = bluetoothAdapter?.bluetoothLeScanner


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
        if (isConnecting(deviceAddress, peerID = null)) {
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

    /**
     * One outgoing connection on its way to becoming a link. A peer can be reachable at several
     * addresses (Android changes them), so attempts are also matched by the advertised peer ID.
     */
    private class ConnectAttempt(val address: String, val peerID: String?) {
        val startedAt = System.currentTimeMillis()
        var gatt: BluetoothGatt? = null
        @Volatile var connected = false

        /** Android reports nothing for 30 s when the other end has gone, so make room before that. */
        val mayBeReplaced: Boolean
            get() = !connected &&
                System.currentTimeMillis() - startedAt > MeshConnectionTracker.CONNECTION_RETRY_DELAY
    }

    private val attempts = mutableListOf<ConnectAttempt>() // guarded by itself

    private fun isConnecting(address: String, peerID: String?): Boolean = synchronized(attempts) {
        attempts.any { it.isFor(address, peerID) && !it.mayBeReplaced }
    }

    private fun ConnectAttempt.isFor(address: String, peerID: String?): Boolean =
        this.address == address || (peerID != null && this.peerID == peerID)

    /** Registers a new attempt in place of expired ones, or returns null while one is under way. */
    private fun beginAttempt(address: String, peerID: String?): ConnectAttempt? {
        val attempt = ConnectAttempt(address, peerID)
        val replaced = synchronized(attempts) {
            val same = attempts.filter { it.isFor(address, peerID) }
            if (same.any { !it.mayBeReplaced }) return null
            attempts.removeAll(same)
            attempts.add(attempt)
            same.mapNotNull { it.gatt }
        }
        replaced.forEach(::abandon)
        return attempt
    }

    private fun endAttempt(attempt: ConnectAttempt) {
        synchronized(attempts) { attempts.remove(attempt) }
    }

    private fun abandon(gatt: BluetoothGatt) {
        try {
            gatt.disconnect()
            gatt.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error abandoning connection attempt: ${e.message}")
        }
    }

    // Scan management. Scans start and stop from several threads; scanLock keeps the two in order.
    private val scanLock = Any()
    private var scanCallback: ScanCallback? = null
    
    // Scan rate limiting to prevent "scanning too frequently" errors
    private var lastScanStartTime = 0L
    private var lastScanStopTime = 0L
    @Volatile private var isCurrentlyScanning = false
    private val scanRateLimit = 5000L // Minimum 5 seconds between scan start attempts

    // Self-healing scan state.
    // scanningDesired distinguishes "we want to be scanning but it isn't running" (a fault to recover
    // from) from "scanning is intentionally off" (e.g. duty-cycle OFF window or client disabled).
    @Volatile private var scanningDesired = false
    @Volatile private var lastScanResultTime = 0L
    private var scanRetryCount = 0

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
            combine(powerManager.profile, DebugSettingsManager.getInstance().bleLongRangeMode) { profile, mode ->
                Triple(profile.mode, profile.ble, mode)
            }.distinctUntilChanged()
                .collectLatest { (_, schedule, _) ->
                    try {
                        scan(schedule)
                    } finally {
                        if (newRun === run) onScanStateChanged(false)
                    }
                }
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
        clientPhyStates.forEach { (id, state) -> closePhy(id, state.gatt.device.address, null) }
        onScanStateChanged(false)

        val abandoned = synchronized(attempts) {
            attempts.mapNotNull { it.gatt }.also { attempts.clear() }
        }
        abandoned.forEach(::abandon)
        Log.i(TAG, "GATT client manager stopped")
    }

    /** Live media has the radio to itself while there is a link that it can flow over. */
    private val isPausedForLiveMedia: Boolean
        get() = LiveMediaLinkBoost.isActive && connectionTracker.getConnectedDeviceCount() > 0

    /**
     * Pause active BLE scanning while live media is flowing over existing links so the radio
     * does not preempt GATT writes/notifications; resume scanning as soon as live media ends.
     */
    fun setLiveMediaBoost(active: Boolean): Unit = synchronized(scanLock) {
        if (active) {
            if (isPausedForLiveMedia) stopScanning()
        } else {
            startScanning()
        }
    }

    /**
     * Handle scan state changes from power manager
     */
    fun onScanStateChanged(shouldScan: Boolean) {
        synchronized(scanLock) {
            scanningDesired = shouldScan
            if (shouldScan) startScanning() else stopScanning()
        }
    }
    
    /**
     * Start scanning with rate limiting
     */
    private fun startScanning(): Unit = synchronized(scanLock) {
        val run = run ?: return@synchronized
        if (!scanningDesired || isPausedForLiveMedia) return@synchronized
        val scanner = bleScanner
            ?: return@synchronized scheduleScanRestart("no-scanner", SCAN_RETRY_BASE_MS)
        if (!permissionManager.hasBluetoothPermissions()) return@synchronized
        
        // Rate limit scan starts to prevent "scanning too frequently" errors
        val currentTime = System.currentTimeMillis()
        if (isCurrentlyScanning) {
            return@synchronized
        }

        val timeSinceLastStart = currentTime - lastScanStartTime
        if (timeSinceLastStart < scanRateLimit) {
            val remainingWait = scanRateLimit - timeSinceLastStart
            Log.d(TAG, "Scan rate limited: waiting ${remainingWait}ms before starting scan")
            
            // Schedule delayed scan start
            run.launch {
                delay(remainingWait)
                startScanning()
            }
            return@synchronized
        }
        
        val scanFilter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID))
            .build()
        
        val scanFilters = listOf(scanFilter)

        // Reuse one callback: the stack tracks scans by callback identity, so a replaced callback
        // could never stop or recognize a scan registered under the previous one.
        scanCallback = scanCallback ?: object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { result ->
                    handleScanResult(result)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                isCurrentlyScanning = false
                lastScanStopTime = System.currentTimeMillis()
                // The stack keeps a registration that fails after startScan; release it regardless
                // of the flag so the next start doesn't report already-started.
                stopScanning(force = true)
                if (extendedScan && errorCode != 6 && errorCode != ScanCallback.SCAN_FAILED_ALREADY_STARTED) {
                    BleLinkDiagnostics.onExtendedScanRejected(errorCode)
                    scheduleScanRestart("legacy-fallback", SCAN_RETRY_BASE_MS)
                    return
                }
                when (errorCode) {
                    1 -> {
                        // Already started: the stack thought a scan was running. It was stopped
                        // above, so re-arm with backoff from a clean state.
                        scheduleScanRestart("already-started", SCAN_RETRY_BASE_MS)
                    }
                    2 -> {
                        // App registration failed: common transient stack fault. Previously had NO
                        // retry, which left discovery dead until a manual BLE toggle.
                        scheduleScanRestart("registration-failed", SCAN_RETRY_BASE_MS)
                    }
                    3 -> {
                        scheduleScanRestart("internal-error", SCAN_RETRY_BASE_MS)
                    }
                    4 -> Unit // permanent: don't retry
                    5 -> {
                        // Out of hardware resources: back off longer so other scanners/connections
                        // can free up before we try again.
                        scheduleScanRestart("out-of-resources", SCAN_RETRY_BASE_MS * 3)
                    }
                    6 -> {
                        scheduleScanRestart("too-frequently", 10_000L)
                    }
                    else -> {
                        scheduleScanRestart("unknown-$errorCode", SCAN_RETRY_BASE_MS)
                    }
                }
                Log.e(TAG, "Scan failed: $errorCode")
            }
        }
        
        try {
            lastScanStartTime = currentTime
            isCurrentlyScanning = true
            
            extendedScan = BleLongRangePolicy.shouldUseExtendedScan(
                longRangeMode(), capabilities(), BleLinkDiagnostics.isExtendedScanRejected()
            )
            scanner.startScan(scanFilters, powerManager.getScanSettings(extendedScan), scanCallback)
            BleLinkDiagnostics.onScanMode(
                if (extendedScan) BleLinkDiagnostics.ScanMode.EXTENDED_ALL_PHYS else BleLinkDiagnostics.ScanMode.LEGACY_1M
            )
            Log.i(TAG, "BLE scan started")
        } catch (e: Exception) {
            Log.e(TAG, "Exception starting scan: ${e.message}")
            isCurrentlyScanning = false
            if (extendedScan) {
                BleLinkDiagnostics.onExtendedScanRejected(ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED)
                scheduleScanRestart("legacy-fallback", SCAN_RETRY_BASE_MS)
            }
        }
    }
    
    /**
     * Stop scanning
     */
    private fun stopScanning(force: Boolean = false): Unit = synchronized(scanLock) {
        if (!isCurrentlyScanning && !force) return@synchronized
        BleLinkDiagnostics.onScanMode(BleLinkDiagnostics.ScanMode.STOPPED)
        // Without a scanner Bluetooth is off, which has already ended the scan.
        isCurrentlyScanning = false
        lastScanStopTime = System.currentTimeMillis()
        val callback = scanCallback ?: return@synchronized
        try {
            bleScanner?.stopScan(callback)
            Log.i(TAG, "BLE scan stopped")
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping scan: ${e.message}")
        }
    }

    /**
     * Schedule a scan restart with incremental backoff. Used to recover from transient scan
     * failures that previously had no retry path (codes 2/3/5), leaving discovery dead until a
     * manual BLE toggle.
     */
    private fun scheduleScanRestart(reason: String, baseDelayMs: Long) {
        scanRetryCount++
        val delayMs = (baseDelayMs * scanRetryCount).coerceAtMost(SCAN_MAX_RETRY_DELAY_MS)
        Log.w(TAG, "Scheduling scan restart in ${delayMs}ms (attempt $scanRetryCount, reason=$reason)")
        run?.launch {
            delay(delayMs)
            startScanning()
        }
    }

    /**
     * Periodic watchdog that self-heals the scanner. Android can stop a scan without ever invoking
     * onScanFailed (internal stack reset, Doze, background throttling), which leaves the app
     * believing it is scanning while it is not. This re-arms the scanner in those cases.
     */
    private suspend fun watchScanner() {
        while (true) {
            delay(SCAN_WATCHDOG_INTERVAL_MS)
            if (isPausedForLiveMedia) continue
            val now = System.currentTimeMillis()
            if (!isCurrentlyScanning) {
                Log.w(TAG, "Watchdog: scan desired but not running -> restarting scan")
                startScanning()
            } else if (lastScanResultTime > 0L &&
                now - lastScanResultTime > SCAN_STALE_RESULT_MS &&
                now - lastScanStartTime > SCAN_STALE_RESULT_MS) {
                // We think we're scanning but haven't seen anything for a long time. The scan
                // may have silently died (flag wedged true). Force a clean re-arm.
                Log.w(TAG, "Watchdog: no scan results for ${(now - lastScanResultTime) / 1000}s -> forcing scan restart")
                forceRestartScan()
            }
        }
    }

    /**
     * Force a clean scan restart, clearing a possibly-wedged isCurrentlyScanning flag.
     */
    private suspend fun forceRestartScan() {
        stopScanning()
        delay(500)
        startScanning()
    }
    
    /**
     * Handle scan result and initiate connection if appropriate
     */
    private fun handleScanResult(result: ScanResult) {
        if (run == null) return
        val device = result.device
        val rssi = result.rssi
        val deviceAddress = device.address
        val scanRecord = result.scanRecord
        
        // CRITICAL: Only process devices that have our service UUID
        val hasOurService = scanRecord?.serviceUuids?.any { it.uuid == AppConstants.Mesh.Gatt.SERVICE_UUID } == true
        if (!hasOurService) {
            return
        }

        val isLegacy = result.isLegacy
        val primaryPhy = result.primaryPhy
        val heardOnCoded = !isLegacy && primaryPhy == BluetoothDevice.PHY_LE_CODED
        BleLinkDiagnostics.onScanResult(isLegacy, primaryPhy, rssi)
        // Proof the scanner is alive and finding our network: refresh liveness and clear backoff.
        lastScanResultTime = System.currentTimeMillis()
        scanRetryCount = 0

        // Try to extract peerID from Service Data (if available) for stable identity
        val serviceData = scanRecord?.getServiceData(ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID))
        val peerID = if (serviceData != null && serviceData.size >= 8) {
            serviceData.toHexString()
        } else {
            null
        }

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
                        primaryPhy = primaryPhy, isLegacy = isLegacy,
                        peerID = peerID
                    )
                )
            } catch (_: Exception) { }
        }

        // Power-aware RSSI filtering
        if (rssi < BleLongRangePolicy.connectRssiThreshold(longRangeMode(), powerManager.profile.value.mode, heardOnCoded)) {
            return
        }
        
        // One attempt per peer: a second one to another of its addresses would double every packet.
        if (isConnecting(deviceAddress, peerID)) {
            return
        }

        // Avoid initiating new GATT connections while live media is saturating existing links.
        if (isPausedForLiveMedia) return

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
            connectToDevice(device, rssi, peerID, primaryPhy)
        }
    }
    
    /**
     * Connect to a device as GATT client
     */
    @Suppress("DEPRECATION")
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun connectToDevice(device: BluetoothDevice, rssi: Int, peerID: String? = null, advertisedPhy: Int? = null) {
        val run = run ?: return
        if (!permissionManager.hasBluetoothPermissions()) return

        val deviceAddress = device.address
        val attempt = beginAttempt(deviceAddress, peerID) ?: return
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
                    closePhy(it.linkID, deviceAddress, null)
                    delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
                }
                if (disconnected.get() || !run.isActive) {
                    // Ended meanwhile: the cleanup may already have passed this link by.
                    connectionTracker.removeDeviceConnectionIfCurrent(deviceAddress, linkID)
                        ?.let { connectionTracker.closeClientConnections(listOf(it)) }
                    return
                }
                BleLinkDiagnostics.onLinkOpened(linkID, deviceAddress, isClient = true, advertisedPhy, rssi)
                BleLinkDiagnostics.onLinkState(linkID, "negotiating")
                clientPhyStates[linkID] = ClientPhyState(linkID, gatt, rssi.takeIf { it != Int.MIN_VALUE })
                readLinkPhy(gatt)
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
                                endAttempt(attempt)
                                try { gatt.disconnect() } catch (_: Exception) { }
                            }
                        }
                        // A new link has no peer yet; when only named peers are boosted the
                        // periodic repeat picks it up once its peer is known.
                        if (LiveMediaLinkBoost.isActive && LiveMediaLinkBoost.targets() == null && !disconnected.get()) {
                            delay(300)
                            if (!disconnected.get()) {
                                runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                            }
                        }
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    disconnected.set(true)
                closePhy(linkID, deviceAddress, status)
                    endAttempt(attempt)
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
                    endAttempt(attempt)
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
                                endAttempt(attempt)
                                gatt.disconnect()
                                return
                            }

                            gatt.setCharacteristicNotification(characteristic, true)
                            val descriptor = characteristic.getDescriptor(AppConstants.Mesh.Gatt.DESCRIPTOR_UUID)
                            if (descriptor != null) {
                                endAttempt(attempt)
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
                                        BleLinkDiagnostics.onLinkState(linkID, "connected")
                                        delegate?.onDeviceConnected(device, linkID, isClient = true)
                                        clientPhyStates[linkID]?.let { state ->
                                            requestInitialPhy(state)
                                            startRssiPolling(state)
                                        }
                                    }
                                }
                            } else {
                                Log.e(TAG, "Client: CCCD descriptor not found for $deviceAddress")
                                endAttempt(attempt)
                                gatt.disconnect()
                            }
                        } else {
                            Log.e(TAG, "Client: Required characteristic not found for $deviceAddress")
                            endAttempt(attempt)
                            gatt.disconnect()
                        }
                    } else {
                        Log.e(TAG, "Client: Required service not found for $deviceAddress")
                        endAttempt(attempt)
                        gatt.disconnect()
                    }
                } else {
                    Log.e(TAG, "Client: Service discovery failed with status $status for $deviceAddress")
                    endAttempt(attempt)
                    gatt.disconnect()
                }
            }
            
            override fun onPhyUpdate(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
                onLinkPhy(linkID, txPhy, rxPhy, status, fromUpdate = true)
            }

            override fun onPhyRead(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
                onLinkPhy(linkID, txPhy, rxPhy, status, fromUpdate = false)
            }

            override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) return
                onLinkRssi(linkID, deviceAddress, rssi)
            }

            override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                if (disconnected.get() || !run.isActive) return
                BleLinkDiagnostics.onReceived(linkID)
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
            val mask = BleLongRangePolicy.connectPhyMask(longRangeMode(), capabilities(), advertisedPhy)
            val gatt = if (mask != BluetoothDevice.PHY_LE_1M_MASK) {
                device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE, mask)
            } else {
                device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            }
            if (gatt == null) {
                Log.e(TAG, "connectGatt returned null for $deviceAddress")
                endAttempt(attempt)
                return
            }
            synchronized(attempts) { attempt.gatt = gatt }
            if (!run.isActive) {
                // Stopped meanwhile, when stop() could not see it yet.
                endAttempt(attempt)
                abandon(gatt)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Client: Exception connecting to $deviceAddress: ${e.message}")
            endAttempt(attempt)
        }
    }

    private fun onLinkPhy(linkID: String, txPhy: Int, rxPhy: Int, status: Int, fromUpdate: Boolean) {
        clientPhyStates[linkID]?.let { state ->
            if (status == BluetoothGatt.GATT_SUCCESS) {
                state.txPhy = txPhy
                state.rxPhy = rxPhy
            }
            if (status == BluetoothGatt.GATT_SUCCESS) state.backoff.onPhy(state.isCoded)
        }
        BleLinkDiagnostics.onPhy(linkID, txPhy, rxPhy, status, fromUpdate)
    }

    @SuppressLint("MissingPermission") // guarded by hasBluetoothPermissions()
    private fun readLinkPhy(gatt: BluetoothGatt) {
        if (!permissionManager.hasBluetoothPermissions()) return
        try { gatt.readPhy() } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission") // guarded by hasBluetoothPermissions()
    private fun requestPhy(state: ClientPhyState, coded: Boolean, reason: String? = null) {
        if (!permissionManager.hasBluetoothPermissions()) return
        reason?.let {
            BleLinkDiagnostics.event(
                "Adaptive: client ${state.gatt.device.address} -> ${if (coded) "Coded" else "1M"} ($it)"
            )
        }
        try {
            state.lastRequestAt = System.currentTimeMillis()
            if (coded) {
                state.codedRequests++
                val coding = codedCoding()
                BleLinkDiagnostics.onPhyRequested(state.linkID, "Coded ${coding.label}")
                state.gatt.setPreferredPhy(
                    BluetoothDevice.PHY_LE_CODED_MASK,
                    BluetoothDevice.PHY_LE_CODED_MASK,
                    BleLongRangePolicy.phyOption(coding)
                )
            } else {
                BleLinkDiagnostics.onPhyRequested(state.linkID, "1M")
                state.gatt.setPreferredPhy(
                    BluetoothDevice.PHY_LE_1M_MASK,
                    BluetoothDevice.PHY_LE_1M_MASK,
                    BluetoothDevice.PHY_OPTION_NO_PREFERRED
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "setPreferredPhy failed: ${e.message}")
        }
    }

    private fun requestInitialPhy(state: ClientPhyState) {
        when (longRangeMode()) {
            BleLongRangeMode.MAX_RANGE ->
                if (capabilities().leCodedPhy && !state.isCoded) requestPhy(state, coded = true)
            // ADAPTIVE decides from the first link RSSI reading (see onLinkRssi), not the scan RSSI:
            // advertisement RSSI was measured 20+ dB away from link RSSI on real devices.
            BleLongRangeMode.ADAPTIVE -> Unit
            BleLongRangeMode.OFF -> Unit
        }
    }

    private fun applyDecision(state: ClientPhyState, decision: AdaptivePhyController.Decision, rssi: Int?) {
        if (!state.backoff.allow(decision.target, System.currentTimeMillis())) return
        val coded = decision.target == AdaptivePhyController.Target.CODED
        requestPhy(state, coded, reasonText(decision.reason, rssi))
        // Some remotes change nothing without a callback: re-read so the state is known.
        run?.launch {
            delay(PHY_REREAD_DELAY_MS)
            if (clientPhyStates[state.linkID] === state) readLinkPhy(state.gatt)
        }
    }

    /**
     * Feed a send result into the ADAPTIVE controller: repeated failures on a 1M link move it to
     * Coded before the link drops.
     */
    fun onSendResult(linkID: String, success: Boolean) {
        if (longRangeMode() != BleLongRangeMode.ADAPTIVE) return
        val state = clientPhyStates[linkID] ?: return
        if (!capabilities().leCodedPhy) return
        state.adaptive.onSendResult(success, state.isCoded)?.let { applyDecision(state, it, null) }
    }

    /**
     * Smoothed link RSSI of our outgoing connection to [peerID], if any. Incoming connections from
     * the same peer cover the same radio path, so they follow this measurement.
     */
    fun outgoingSmoothedRssi(peerID: String): Int? =
        clientPhyStates.values.firstOrNull { state ->
            val address = state.gatt.device.address
            (connectionTracker.getObservedPeerForLink(address, state.linkID)) == peerID
        }?.adaptive?.smoothedRssi?.toInt()

    /** True when we hold an outgoing connection on [address] (its server-side report is a mirror). */
    fun hasOutgoingLink(address: String): Boolean =
        clientPhyStates.values.any { it.gatt.device.address == address }

    /**
     * Sample link RSSI every few seconds (a local controller read, no extra airtime). Feeds the
     * diagnostics and the ADAPTIVE PHY controller, and replaces the stale scan-time RSSI.
     */
    @SuppressLint("MissingPermission") // guarded by hasBluetoothPermissions()
    private fun startRssiPolling(state: ClientPhyState) {
        if (longRangeMode() == BleLongRangeMode.OFF) return
        state.rssiJob?.cancel()
        state.rssiJob = run?.launch {
            while (isActive && clientPhyStates[state.linkID] === state) {
                try {
                    if (permissionManager.hasBluetoothPermissions()) state.gatt.readRemoteRssi()
                } catch (_: Exception) { }
                // ADAPTIVE samples faster near a switching threshold, slower when far from it.
                delay(
                    if (longRangeMode() == BleLongRangeMode.ADAPTIVE) state.adaptive.pollIntervalMs(state.isCoded)
                    else RSSI_POLL_INTERVAL_MS
                )
            }
        }
    }

    private fun onLinkRssi(linkID: String, deviceAddress: String, rssi: Int) {
        if (!connectionTracker.updateDeviceConnectionIfCurrent(deviceAddress, linkID) { it.copy(rssi = rssi) }) return
        BleLinkDiagnostics.onLinkRssi(linkID, rssi)
        delegate?.onRSSIUpdated(deviceAddress, rssi)

        val state = clientPhyStates[linkID] ?: return
        val now = System.currentTimeMillis()
        when (longRangeMode()) {
            BleLongRangeMode.ADAPTIVE -> {
                if (!capabilities().leCodedPhy) return
                // The first link reading doubles as the "weak at connect" check.
                val first = state.adaptive.smoothedRssi == null
                val decision = if (first) state.adaptive.onConnected(rssi, state.isCoded) else null
                (decision ?: state.adaptive.onRssi(rssi, state.isCoded, now))?.let { applyDecision(state, it, rssi) }
                val wanted = if (state.isCoded) AdaptivePhyController.Target.ONE_M else AdaptivePhyController.Target.CODED
                BleLinkDiagnostics.onAdaptiveState(
                    linkID,
                    state.adaptive.smoothedRssi?.toInt(),
                    listOfNotNull(
                        state.backoff.refusalNote(wanted, now),
                        state.adaptive.pendingNote(state.isCoded, now)
                    ).joinToString("; ").ifEmpty { null }
                )
            }
            BleLongRangeMode.MAX_RANGE -> {
                // The remote (or its stack) can move the link off Coded; ask again, bounded.
                if (!state.isCoded &&
                    state.codedRequests < MAX_CODED_REQUESTS_PER_LINK &&
                    now - state.lastRequestAt > CODED_RETRY_AFTER_MS &&
                    capabilities().leCodedPhy
                ) {
                    requestPhy(state, coded = true)
                }
            }
            BleLongRangeMode.OFF -> Unit
        }
    }

    /**
     * Re-apply the PHY policy to current client links after a mode or coding change.
     * [recodeCodedLinks] re-requests Coded on links already on Coded so a new coding takes effect.
     */
    fun applyLinkPhyPolicy(recodeCodedLinks: Boolean = false) {
        val mode = longRangeMode()
        clientPhyStates.values.forEach { state ->
            when (mode) {
                BleLongRangeMode.OFF -> {
                    state.rssiJob?.cancel()
                    state.rssiJob = null
                    if (state.txPhy != BluetoothDevice.PHY_LE_1M) requestPhy(state, coded = false)
                }
                BleLongRangeMode.MAX_RANGE -> {
                    state.codedRequests = 0
                    if (!state.isCoded || recodeCodedLinks) requestPhy(state, coded = true)
                    if (state.rssiJob?.isActive != true) startRssiPolling(state)
                }
                BleLongRangeMode.ADAPTIVE -> {
                    if (state.rssiJob?.isActive != true) startRssiPolling(state)
                }
            }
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

    /**
     * Scan on [schedule] until cancelled, without ever disabling background discovery.
     */
    private suspend fun scan(schedule: PowerManager.BleSchedule) {
        if (schedule.continuousScan) {
            onScanStateChanged(true)
            watchScanner()
        }
        // Duty-cycled scans are re-armed every window, so the watchdog would only create
        // background wakeups during intentional OFF periods.
        while (true) {
            onScanStateChanged(true)
            delay(schedule.scanOnMs)
            onScanStateChanged(false)
            delay(schedule.scanOffMs)
        }
    }
}

internal fun reasonText(reason: AdaptivePhyController.Reason, rssi: Int?): String {
    val signal = rssi?.let { " $it dBm" } ?: ""
    return when (reason) {
        AdaptivePhyController.Reason.WEAK_SIGNAL -> "weak signal$signal"
        AdaptivePhyController.Reason.SIGNAL_DROP -> "sudden signal drop$signal"
        AdaptivePhyController.Reason.SEND_FAILURES -> "repeated send failures"
        AdaptivePhyController.Reason.WEAK_AT_CONNECT -> "weak at connect$signal"
        AdaptivePhyController.Reason.STRONG_SIGNAL -> "strong, stable signal$signal"
    }
}
