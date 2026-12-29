package com.bitchat.android.mesh

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    private val powerManager: PowerManager,
    private val delegate: BluetoothConnectionManagerDelegate?,
    private val myPeerID: String
) {
    
    companion object {
        private const val ADAPTIVE_EVAL_INTERVAL_MS = 2_000L
        // A remote that moves a link back to 1M on its own is trusted for this long
        private const val REMOTE_CHOICE_HOLD_MS = 60_000L
        private const val OWN_REQUEST_WINDOW_MS = 5_000L
        // A Coded hold we can't re-check (no outgoing link to measure) is dropped after this.
        private const val UNMEASURED_HOLD_MS = 120_000L
        private const val TAG = "BluetoothGattServerManager"
        private const val SERVER_SETTLE_MS = 100L     // lets the stack release a previous server
        private const val ADVERTISE_SETTLE_MS = 300L  // lets the server, or a mode change, settle
        private const val RETRY_BASE_MS = 3_000L      // backoff step for transient failures
        private const val MAX_RETRY_DELAY_MS = 30_000L
    }
    
    private class ServerPhyState(val device: BluetoothDevice, val linkID: String) {
        val adaptive = AdaptivePhyController { BleAdaptiveSettings.current() }
        @Volatile var txPhy: Int = 0
        @Volatile var rxPhy: Int = 0
        @Volatile var lastRequestAt: Long = 0L
        @Volatile var remoteChose1mUntil: Long = 0L
        /** When we set a Coded-only preference on this link; null when we hold none. */
        @Volatile var codedHeldSince: Long? = null
        val backoff = PhyRequestBackoff()
        val isCoded: Boolean get() = txPhy == BluetoothDevice.PHY_LE_CODED && rxPhy == BluetoothDevice.PHY_LE_CODED
    }

    private val serverPhyStates = ConcurrentHashMap<String, ServerPhyState>()


    /** Set by the connection manager: true when [address] is our own outgoing connection. */
    var isOwnOutgoing: (String) -> Boolean = { false }

    /** Set by the connection manager: smoothed link RSSI of our outgoing connection to a peer. */
    var outgoingLinkRssi: (String) -> Int? = { null }
    private fun longRangeMode(): BleLongRangeMode =
        try {
            com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().bleLongRangeMode.value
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
            launch { startAdaptiveLoop() }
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
            serverPhyStates.forEach { (id, state) -> BleLinkDiagnostics.onLinkClosed(id, state.device.address, null) }
            serverPhyStates.clear()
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
                            serverPhyStates.remove(it.linkID)
                            BleLinkDiagnostics.onLinkClosed(it.linkID, device.address, null)
                            delegate?.onDeviceDisconnected(it.device, it.linkID, it.observedPeerID)
                        }
                        if (!run.isActive) {
                            // Stopped meanwhile: the cleanup may already have passed this link by.
                            connectionTracker.removeDeviceConnectionIfCurrent(device.address, linkID)
                            return
                        }
                        BleLinkDiagnostics.onLinkOpened(
                            linkID, device.address, isClient = false, discoveredPhy = null,
                            rssi = rssi.takeIf { it != Int.MIN_VALUE }
                        )
                        BleLinkDiagnostics.onLinkState(linkID, "connected")
                        serverPhyStates[linkID] = ServerPhyState(device, linkID)
                        readServerPhy(device)
                        if (longRangeMode() == BleLongRangeMode.OFF &&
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
                                requestLinkPhy(device, linkID)
                                delegate?.onDeviceConnected(device, linkID, isClient = false)
                            }
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        Log.i(TAG, "Disconnected from ${device.address} (server)")
                        val removed = connectionTracker.removeServerConnection(device.address)
                        removed?.let {
                            serverPhyStates.remove(it.linkID)
                            BleLinkDiagnostics.onLinkClosed(it.linkID, device.address, status)
                        }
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
                        BleLinkDiagnostics.onReceived(linkID)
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

            override fun onPhyUpdate(device: BluetoothDevice, txPhy: Int, rxPhy: Int, status: Int) {
                if (!run.isActive) return
                connectionTracker.getServerLinkID(device.address)?.let { linkID ->
                    serverPhyStates[linkID]?.let { state ->
                        if (status == BluetoothGatt.GATT_SUCCESS) {
                            val now = System.currentTimeMillis()
                            // The remote moved the link off Coded without us asking: respect its choice.
                            if (state.isCoded && txPhy != BluetoothDevice.PHY_LE_CODED &&
                                now - state.lastRequestAt > OWN_REQUEST_WINDOW_MS
                            ) {
                                state.remoteChose1mUntil = now + REMOTE_CHOICE_HOLD_MS
                            }
                            state.txPhy = txPhy
                            state.rxPhy = rxPhy
                            state.backoff.onPhy(state.isCoded)
                        }
                    }
                    BleLinkDiagnostics.onPhy(linkID, txPhy, rxPhy, status, fromUpdate = true)
                }
            }

            override fun onPhyRead(device: BluetoothDevice, txPhy: Int, rxPhy: Int, status: Int) {
                if (!run.isActive) return
                connectionTracker.getServerLinkID(device.address)?.let { linkID ->
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        serverPhyStates[linkID]?.let {
                            it.txPhy = txPhy
                            it.rxPhy = rxPhy
                            it.backoff.onPhy(it.isCoded)
                        }
                    }
                    BleLinkDiagnostics.onPhy(linkID, txPhy, rxPhy, status, fromUpdate = false)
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
        combine(powerManager.profile, com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().bleLongRangeMode) {
            profile, range -> profile.mode to range
        }.distinctUntilChanged().collectLatest { (mode, _) ->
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
        // While Bluetooth is not ready, Android also says that advertising is not supported.
        if (bluetoothAdapter == null || (bluetoothAdapter.isEnabled && !bluetoothAdapter.isMultipleAdvertisementSupported)) {
            Log.w(TAG, "Not advertising: not available on this device")
            return false
        }
        val advertiser = bluetoothAdapter.bluetoothLeAdvertiser ?: return true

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
                BleLinkDiagnostics.onLegacyAdvertiser(BleLinkDiagnostics.AdvertiserState.ACTIVE)
                Log.i(TAG, "Advertising started (power mode: $mode)")
            }

            override fun onStartFailure(errorCode: Int) {
                BleLinkDiagnostics.onLegacyAdvertiser(BleLinkDiagnostics.AdvertiserState.FAILED, errorCode)
                Log.e(TAG, "Advertising failed: $errorCode")
                failure.complete(errorCode)
            }
        }

        return try {
            BleLinkDiagnostics.onLegacyAdvertiser(BleLinkDiagnostics.AdvertiserState.STARTING)
            val settings = powerManager.getAdvertiseSettings(longRange = longRangeMode() != BleLongRangeMode.OFF)
            advertiser.startAdvertising(settings, data, scanResponse, callback)
            val error = coroutineScope {
                val coded = launch { advertiseCoded(advertiser, peerIDBytes) }
                try { failure.await() } finally { coded.cancel() }
            }
            when (error) {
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
            BleLinkDiagnostics.onLegacyAdvertiser(BleLinkDiagnostics.AdvertiserState.STOPPED)
            BleLinkDiagnostics.onCodedAdvertiser(BleLinkDiagnostics.AdvertiserState.STOPPED)
            try {
                advertiser.stopAdvertising(callback)
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping advertising: ${e.message}")
            }
        }
    }

    private suspend fun advertiseCoded(advertiser: BluetoothLeAdvertiser, peerIDBytes: ByteArray) {
        val mode = longRangeMode()
        val caps = capabilities()
        BleLinkDiagnostics.setMode(mode)
        if (mode == BleLongRangeMode.OFF) {
            BleLinkDiagnostics.onCodedAdvertiser(BleLinkDiagnostics.AdvertiserState.DISABLED)
            return
        }
        if (!BleLongRangePolicy.shouldAdvertiseCoded(mode, caps)) {
            BleLinkDiagnostics.onCodedAdvertiser(BleLinkDiagnostics.AdvertiserState.UNSUPPORTED)
            return
        }
        val tuning = BleLongRangePolicy.codedAdvertisingParams(powerManager.profile.value.mode)
        val parameters = AdvertisingSetParameters.Builder()
            .setLegacyMode(false)
            .setConnectable(true)
            .setScannable(false)
            .setPrimaryPhy(BluetoothDevice.PHY_LE_CODED)
            .setSecondaryPhy(BluetoothDevice.PHY_LE_CODED)
            .setInterval(tuning.interval.also { BleLinkDiagnostics.onCodedAdvertisingInterval(it) })
            .setTxPowerLevel(tuning.txPowerLevel)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID))
            .addServiceData(ParcelUuid(AppConstants.Mesh.Gatt.SERVICE_UUID), peerIDBytes)
            .setIncludeTxPowerLevel(false)
            .setIncludeDeviceName(false)
            .build()

        var attempt = 0
        while (true) {
            val failure = CompletableDeferred<Int>()
            val callback = object : AdvertisingSetCallback() {
                override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
                    if (!failure.isActive) return
                    if (status == ADVERTISE_SUCCESS) {
                        BleLinkDiagnostics.onCodedAdvertiser(
                            BleLinkDiagnostics.AdvertiserState.ACTIVE, txPowerDbm = txPower
                        )
                    } else {
                        failure.complete(status)
                    }
                }
            }
            val status = try {
                BleLinkDiagnostics.onCodedAdvertiser(BleLinkDiagnostics.AdvertiserState.STARTING)
                advertiser.startAdvertisingSet(parameters, data, null, null, null, callback)
                failure.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BleLinkDiagnostics.onCodedAdvertiser(BleLinkDiagnostics.AdvertiserState.FAILED)
                return
            } finally {
                failure.cancel()
                runCatching { advertiser.stopAdvertisingSet(callback) }
            }
            val permanent = status == AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED ||
                status == AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE
            BleLinkDiagnostics.onCodedAdvertiser(
                if (permanent) BleLinkDiagnostics.AdvertiserState.UNSUPPORTED else BleLinkDiagnostics.AdvertiserState.FAILED,
                error = status
            )
            if (permanent || ++attempt > 5) return
            delay(retryDelay(attempt))
        }
    }

    @SuppressLint("MissingPermission") // guarded by hasBluetoothPermissions()
    private fun readServerPhy(device: BluetoothDevice) {
        if (!permissionManager.hasBluetoothPermissions()) return
        try { gattServer?.readPhy(device) } catch (_: Exception) { }
    }

    @SuppressLint("MissingPermission") // guarded by hasBluetoothPermissions()
    private fun requestLinkPhy(device: BluetoothDevice, linkID: String) {
        val server = gattServer ?: return
        if (!permissionManager.hasBluetoothPermissions()) return
        val mode = longRangeMode()
        try {
            if (BleLongRangePolicy.shouldRequestCodedOnConnect(mode, capabilities())) {
                val coding = codedCoding()
                serverPhyStates[linkID]?.codedHeldSince = System.currentTimeMillis()
                BleLinkDiagnostics.onPhyRequested(linkID, "Coded ${coding.label}")
                server.setPreferredPhy(
                    device,
                    BluetoothDevice.PHY_LE_CODED_MASK,
                    BluetoothDevice.PHY_LE_CODED_MASK,
                    BleLongRangePolicy.phyOption(coding)
                )
            } else if (mode != BleLongRangeMode.OFF) {
                server.readPhy(device)
            }
        } catch (e: Exception) {
            Log.w(TAG, "PHY request failed for ${device.address}: ${e.message}")
        }
    }

    private suspend fun startAdaptiveLoop() {
        com.bitchat.android.diagnostics.DebugSettingsManager.getInstance().bleLongRangeMode.collectLatest { mode ->
            if (mode != BleLongRangeMode.ADAPTIVE || !capabilities().leCodedPhy) return@collectLatest
            while (true) {
                delay(ADAPTIVE_EVAL_INTERVAL_MS)
                serverPhyStates.values.forEach { evaluateAdaptive(it) }
            }
        }
    }

    internal fun onLinkRemoved(device: BluetoothDevice, id: String) {
        if (serverPhyStates.remove(id) == null) return
        BleLinkDiagnostics.onLinkClosed(id, device.address, null)
        // A renewed subscription replaces the link ID without reconnecting the radio.
        val next = connectionTracker.getServerLinkID(device.address) ?: return
        if (next == id || serverPhyStates.putIfAbsent(next, ServerPhyState(device, next)) != null) return
        BleLinkDiagnostics.onLinkOpened(next, device.address, false, null, null)
        BleLinkDiagnostics.onLinkState(next, "connected")
        readServerPhy(device)
        requestLinkPhy(device, next)
    }

    private fun evaluateAdaptive(state: ServerPhyState) {
        val address = state.device.address
        // Our own outgoing connection reported on the server side: the client controller owns it.
        if (isOwnOutgoing(address)) return
        val peerID = connectionTracker.getObservedPeerForLink(address, state.linkID)
        if (peerID == null) {
            BleLinkDiagnostics.onAdaptiveState(state.linkID, null, "waiting for peer identity")
            return
        }
        val now = System.currentTimeMillis()
        val rssi = outgoingLinkRssi(peerID)
        if (rssi == null) {
            // Held after send failures (or from Max range) with nothing to re-check it against.
            val heldSince = state.codedHeldSince
            if (heldSince != null && now - heldSince > UNMEASURED_HOLD_MS) {
                releaseCodedHold(state, "no outgoing connection to measure the signal")
            }
            BleLinkDiagnostics.onAdaptiveState(
                state.linkID, null, "no outgoing connection to this peer: only send failures switch it"
            )
            return
        }
        BleLinkDiagnostics.onLinkRssi(state.linkID, rssi, source = "outgoing link")
        state.adaptive.onRssi(rssi, state.isCoded, now)?.let { decision ->
            val why = reasonText(decision.reason, rssi) + " (on our outgoing link)"
            val emergency = decision.reason == AdaptivePhyController.Reason.SIGNAL_DROP
            if (decision.target == AdaptivePhyController.Target.CODED) {
                if (emergency || now >= state.remoteChose1mUntil) requestAdaptiveCoded(state, why)
            } else if (state.codedHeldSince != null) {
                releaseCodedHold(state, why)
            }
        }
        BleLinkDiagnostics.onAdaptiveState(
            state.linkID,
            state.adaptive.smoothedRssi?.toInt(),
            when {
                !state.isCoded -> state.adaptive.pendingNote(currentlyCoded = false, nowMs = now)
                state.codedHeldSince != null ->
                    state.adaptive.pendingNote(currentlyCoded = true, nowMs = now)
                        ?.replace("to 1M", "lets the peer return to 1M")
                        ?: "incoming side: holds Coded while the signal is weak"
                else -> "incoming side: the peer chooses when to return to 1M"
            }
        )
    }

    /** Send results on incoming links: repeated failures move a 1M link to Coded. */
    fun onSendResult(linkID: String, success: Boolean) {
        if (longRangeMode() != BleLongRangeMode.ADAPTIVE) return
        val state = serverPhyStates[linkID] ?: return
        if (!capabilities().leCodedPhy) return
        state.adaptive.onSendResult(success, state.isCoded)?.let { decision ->
            requestAdaptiveCoded(state, reasonText(decision.reason, null))
        }
    }

    @SuppressLint("MissingPermission") // guarded by hasBluetoothPermissions()
    private fun requestAdaptiveCoded(state: ServerPhyState, reason: String) {
        val server = gattServer ?: return
        if (!permissionManager.hasBluetoothPermissions()) return
        val now = System.currentTimeMillis()
        if (state.isCoded) return
        // Spaced retries: the remote may refuse silently (no Coded support, or it holds 1M).
        if (!state.backoff.allow(AdaptivePhyController.Target.CODED, now)) return
        try {
            state.lastRequestAt = now
            state.codedHeldSince = now
            val coding = codedCoding()
            BleLinkDiagnostics.event("Adaptive: server ${state.device.address} -> Coded ($reason)")
            BleLinkDiagnostics.onPhyRequested(state.linkID, "Coded ${coding.label}")
            server.setPreferredPhy(
                state.device,
                BluetoothDevice.PHY_LE_CODED_MASK,
                BluetoothDevice.PHY_LE_CODED_MASK,
                BleLongRangePolicy.phyOption(coding)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Adaptive PHY request failed for ${state.device.address}: ${e.message}")
        }
        // A refused or no-op change may produce no callback: re-read so the state is known.
        run?.launch {
            delay(2_000L)
            if (serverPhyStates[state.linkID] === state) readServerPhy(state.device)
        }
    }

    /**
     * Drop our Coded-only preference on an incoming link so the side that opened it can move it
     * back to 1M. This does not request 1M itself: if the peer still wants Coded, the link stays.
     */
    @SuppressLint("MissingPermission") // guarded by hasBluetoothPermissions()
    private fun releaseCodedHold(state: ServerPhyState, reason: String) {
        val server = gattServer ?: return
        if (!permissionManager.hasBluetoothPermissions()) return
        state.codedHeldSince = null
        state.backoff.reset()
        val anyPhy = BluetoothDevice.PHY_LE_1M_MASK or BluetoothDevice.PHY_LE_CODED_MASK or
            (if (capabilities().le2MPhy) BluetoothDevice.PHY_LE_2M_MASK else 0)
        try {
            BleLinkDiagnostics.event("Adaptive: server ${state.device.address} releases Coded ($reason)")
            BleLinkDiagnostics.onPhyRequested(state.linkID, "any (peer chooses)")
            server.setPreferredPhy(state.device, anyPhy, anyPhy, BluetoothDevice.PHY_OPTION_NO_PREFERRED)
        } catch (e: Exception) {
            Log.w(TAG, "Adaptive PHY release failed for ${state.device.address}: ${e.message}")
        }
        run?.launch {
            delay(2_000L)
            if (serverPhyStates[state.linkID] === state) readServerPhy(state.device)
        }
    }

    /** Re-apply the PHY policy to current server links after a mode change. */
    @SuppressLint("MissingPermission") // guarded by hasBluetoothPermissions()
    fun applyLinkPhyPolicy() {
        val server = gattServer ?: return
        if (!permissionManager.hasBluetoothPermissions()) return
        val mode = longRangeMode()
        serverPhyStates.forEach { (linkID, state) ->
            val device = state.device
            if (mode == BleLongRangeMode.OFF) {
                serverPhyStates[linkID]?.codedHeldSince = null
                try {
                    BleLinkDiagnostics.onPhyRequested(linkID, "1M")
                    server.setPreferredPhy(
                        device,
                        BluetoothDevice.PHY_LE_1M_MASK,
                        BluetoothDevice.PHY_LE_1M_MASK,
                        BluetoothDevice.PHY_OPTION_NO_PREFERRED
                    )
                } catch (_: Exception) { }
            } else {
                requestLinkPhy(device, linkID)
            }
        }
    }
}
