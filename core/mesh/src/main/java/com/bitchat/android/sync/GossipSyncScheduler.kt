package com.bitchat.android.sync

import android.util.Log
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Runs the periodic sync rounds and the maintenance loop that expires stored packets. */
internal class GossipSyncScheduler(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val monotonicClockMs: () -> Long,
    private val hasPeersProvider: () -> Boolean,
    private val syncIntervalProvider: () -> Long,
    private val syncIntervalFlow: Flow<Long>?,
    private val sendPeriodicSyncRounds: (roundNumber: Int) -> Unit,
    private val onIntervalChanged: () -> Unit,
    private val isMaintenanceIdle: () -> Boolean,
    private val runMaintenance: () -> Unit
) {
    private var periodicJob: Job? = null
    private var cleanupJob: Job? = null
    private val cleanupWakeup = Channel<Unit>(Channel.CONFLATED)

    /** Ends the sleep of the maintenance loop because there may be something to expire or persist. */
    fun wakeMaintenance() {
        cleanupWakeup.trySend(Unit)
    }

    fun start() {
        periodicJob?.cancel()
        var lastTickMonoMs = monotonicClockMs()
        var periodicRoundCount = 0
        periodicJob = scope.launch(ioDispatcher) {
            val intervalFlow = syncIntervalFlow
            if (intervalFlow != null) {
                var firstEmission = true
                intervalFlow.distinctUntilChanged().collectLatest { rawIntervalMs ->
                    if (!firstEmission) {
                        onIntervalChanged()
                    }
                    firstEmission = false
                    val intervalMs = rawIntervalMs.coerceAtLeast(1_000L)
                    while (isActive) {
                        try {
                            // Preserve elapsed time across profile changes instead of restarting
                            // the full timer when returning to the foreground.
                            val elapsedMs = (monotonicClockMs() - lastTickMonoMs).coerceAtLeast(0L)
                            val remainingMs = (intervalMs - elapsedMs).coerceAtLeast(0L)
                            if (remainingMs > 0L) {
                                delay(remainingMs)
                            }
                            lastTickMonoMs = monotonicClockMs()
                            if (hasPeersProvider()) {
                                periodicRoundCount++
                                sendPeriodicSyncRounds(periodicRoundCount)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { Log.e(TAG, "Periodic sync error: ${e.message}") }
                    }
                }
            } else {
                while (isActive) {
                    try {
                        val intervalMs = syncIntervalProvider().coerceAtLeast(1_000L)
                        delay(intervalMs)
                        lastTickMonoMs = monotonicClockMs()
                        if (hasPeersProvider()) {
                            periodicRoundCount++
                            sendPeriodicSyncRounds(periodicRoundCount)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { Log.e(TAG, "Periodic sync error: ${e.message}") }
                }
            }
        }

        // Demand-driven maintenance: sleeps with zero wakeups while all stores are empty & clean.
        cleanupJob?.cancel()
        cleanupJob = scope.launch(ioDispatcher) {
            while (isActive) {
                try {
                    if (isMaintenanceIdle()) {
                        cleanupWakeup.receive()
                        continue
                    }
                    delay(AppConstants.Sync.CLEANUP_INTERVAL_MS)
                    runMaintenance()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.e(TAG, "Periodic cleanup error: ${e.message}") }
            }
        }
    }

    fun stop() {
        periodicJob?.cancel(); periodicJob = null
        cleanupJob?.cancel(); cleanupJob = null
    }

    private companion object {
        const val TAG = "GossipSyncManager"
    }
}
