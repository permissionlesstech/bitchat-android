package com.bitchat.android.mesh.bluetooth

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.util.Log
import com.bitchat.android.diagnostics.DebugSettingsManager
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Starts and stops our GATT server and client.
 *
 * [turnOn] and [turnOff] only say whether Bluetooth mesh is wanted. One coroutine compares that,
 * the phone's Bluetooth and the settings with what is running, and is the only place where server
 * and client start and stop. So a change can neither be missed nor overtake another, whatever
 * caused it and however quickly the next one follows.
 */
internal class BluetoothMeshReconciler(
    private val context: Context,
    private val connectionScope: CoroutineScope,
    private val bluetoothAdapter: BluetoothAdapter?,
    private val settings: DebugSettingsManager,
    private val connectionTracker: BluetoothConnectionTracker,
    private val serverManager: BluetoothGattServerManager,
    private val clientManager: BluetoothGattClientManager,
    private val onLinkDropped: (BluetoothConnectionTracker.DeviceConnection) -> Unit
) {
    /** One time that Bluetooth mesh was asked for, on one time that the phone's Bluetooth was on. */
    private data class Run(val request: Long, val adapterSession: Long)

    /** What should be running. No [run] means nothing. */
    private data class Target(val run: Run?, val server: Boolean, val client: Boolean)

    // The latest request to run, or null while the mesh is not wanted.
    private val request = MutableStateFlow<Long?>(null)
    private val requestCount = AtomicLong()

    // What is running, written only by the reconciler.
    @Volatile private var activeRun: Run? = null

    val isActive: Boolean
        get() = activeRun.let { it != null && it.request == request.value } && settings.bleEnabled.value

    private val reconciler: Job = connectionScope.launch {
        targets().distinctUntilChanged().conflate().collect { target ->
            try {
                reconcile(target)
            } catch (e: Exception) {
                Log.e(TAG, "Could not apply Bluetooth state: ${e.message}", e)
            }
        }
    }

    fun turnOn() {
        // Asking again for what already runs changes nothing.
        request.compareAndSet(null, requestCount.incrementAndGet())
    }

    fun turnOff() {
        request.value = null
    }

    /** Turns everything off for good. */
    suspend fun shutDown() {
        reconciler.cancelAndJoin()
        stopEverything()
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
        dropped.forEach(onLinkDropped)
    }

    private companion object {
        const val TAG = "BluetoothMeshReconciler"
    }
}
