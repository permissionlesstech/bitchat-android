package com.bitchat.android.mesh

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.os.ParcelUuid
import android.util.Log
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Scans for peers that advertise the mesh, and starts over whenever Android lets a scan die.
 *
 * It does nothing while [currentRun] gives null, and what it leaves for later ends with that run.
 */
internal class BluetoothMeshScanner(
    private val bluetoothAdapter: BluetoothAdapter?,
    private val connectionTracker: BluetoothConnectionTracker,
    private val permissionManager: BluetoothPermissionManager,
    private val powerManager: PowerManager,
    private val currentRun: () -> CoroutineScope?,
    private val onPeerHeard: (device: BluetoothDevice, rssi: Int, peerID: String?) -> Unit
) {
    // Android hands out no scanner while Bluetooth is off, so never keep one.
    private val bleScanner: BluetoothLeScanner? get() = bluetoothAdapter?.bluetoothLeScanner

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

    /** Live media has the radio to itself while there is a link that it can flow over. */
    val isPausedForLiveMedia: Boolean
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
        val run = currentRun() ?: return@synchronized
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
            
            scanner.startScan(scanFilters, powerManager.getScanSettings(), scanCallback)
            Log.i(TAG, "BLE scan started")
        } catch (e: Exception) {
            Log.e(TAG, "Exception starting scan: ${e.message}")
            isCurrentlyScanning = false
        }
    }
    
    /**
     * Stop scanning
     */
    private fun stopScanning(force: Boolean = false): Unit = synchronized(scanLock) {
        if (!isCurrentlyScanning && !force) return@synchronized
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
        currentRun()?.launch {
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
     * Handle scan result and pass on who was heard
     */
    private fun handleScanResult(result: ScanResult) {
        if (currentRun() == null) return
        val device = result.device
        val rssi = result.rssi
        val scanRecord = result.scanRecord
        
        // CRITICAL: Only process devices that have our service UUID
        val hasOurService = scanRecord?.serviceUuids?.any { it.uuid == AppConstants.Mesh.Gatt.SERVICE_UUID } == true
        if (!hasOurService) {
            return
        }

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

        onPeerHeard(device, rssi, peerID)
    }

    /**
     * Scan on [schedule] until cancelled, without ever disabling background discovery.
     */
    suspend fun scan(schedule: PowerManager.BleSchedule) {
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

    private companion object {
        const val TAG = "BluetoothMeshScanner"
        // Self-healing scan recovery tuning
        const val SCAN_RETRY_BASE_MS = 3_000L          // base backoff for transient scan failures
        const val SCAN_MAX_RETRY_DELAY_MS = 30_000L    // cap on backoff delay
        const val SCAN_WATCHDOG_INTERVAL_MS = 30_000L  // how often to verify the scanner is alive
        const val SCAN_STALE_RESULT_MS = 120_000L      // force a scan restart if no results for this long
    }
}
