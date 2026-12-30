package com.bitchat.android.services.routing

import android.util.Log
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs the outbox in the background: a pass on every tick while there is work, and one when a
 * Nostr DM relay connects. Start and stop it only while holding the router's monitor.
 */
internal class OutboxScheduler(
    private val outboxWakeup: ReceiveChannel<Unit>,
    private val hasSchedulerWork: () -> Boolean,
    private val tickOutbox: () -> Unit,
    private val nostrRelayConnectedFlow: () -> Flow<Boolean>?,
    private val onNostrConnected: () -> Unit
) {
    private val schedulerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var schedulerJob: Job? = null
    private var relayObserverJob: Job? = null

    val isRunning: Boolean get() = schedulerJob?.isActive == true

    fun startLocked() {
        if (schedulerJob?.isActive != true) {
            schedulerJob = schedulerScope.launch {
                while (isActive) {
                    if (!hasSchedulerWork()) {
                        // Suspend with zero CPU wakeups until a message or dirty save is queued.
                        outboxWakeup.receive()
                        continue
                    }
                    withTimeoutOrNull(OUTBOX_TICK_MS) { outboxWakeup.receive() }
                    if (!hasSchedulerWork()) continue
                    try { tickOutbox() } catch (e: Exception) {
                        Log.w(TAG, "Outbox scheduler tick failed: ${e.message}")
                    }
                }
            }
        }
        startNostrRelayObserverLocked()
    }

    fun stopLocked() {
        schedulerJob?.cancel()
        schedulerJob = null
        relayObserverJob?.cancel()
        relayObserverJob = null
    }

    fun cancelForTesting() {
        relayObserverJob?.cancel()
        schedulerScope.cancel()
    }

    private fun startNostrRelayObserverLocked() {
        if (relayObserverJob?.isActive == true) return
        val connectedFlow = runCatching { nostrRelayConnectedFlow() }.getOrNull() ?: return
        relayObserverJob = schedulerScope.launch {
            var wasConnected = false
            connectedFlow.distinctUntilChanged().collect { connected ->
                if (connected && !wasConnected) {
                    try {
                        onNostrConnected()
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to flush outbox on Nostr reconnect: ${e.message}")
                    }
                }
                wasConnected = connected
            }
        }
    }

    private companion object {
        const val TAG = "MessageRouter"
        const val OUTBOX_TICK_MS = AppConstants.Router.OUTBOX_TICK_MS
    }
}
