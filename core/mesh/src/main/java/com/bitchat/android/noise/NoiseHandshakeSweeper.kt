package com.bitchat.android.noise

import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Repeats [sweep] on its own daemon thread for as long as [isNeeded] finds something to expire. */
internal class NoiseHandshakeSweeper(
    private val sweep: () -> Unit,
    private val isNeeded: () -> Boolean
) {
    private val sweepLock = Any()
    private var sweepScheduler: ScheduledExecutorService? = null
    private var pendingSweep: ScheduledFuture<*>? = null
    @Volatile
    private var isShutdown = false

    private val sweepRunnable = Runnable {
        try {
            sweep()
        } catch (e: Exception) {
            Log.w(TAG, "Handshake sweep failed: ${e.message}")
        } finally {
            synchronized(sweepLock) {
                pendingSweep = null
                if (!isShutdown && isNeeded()) {
                    scheduleNextSweepLocked()
                }
            }
        }
    }

    fun ensureScheduled() {
        synchronized(sweepLock) {
            if (isShutdown || pendingSweep != null) return
            scheduleNextSweepLocked()
        }
    }

    private fun scheduleNextSweepLocked() {
        val scheduler = sweepScheduler ?: Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "NoiseHandshakeSweeper").apply { isDaemon = true }
        }.also { sweepScheduler = it }
        if (!scheduler.isShutdown) {
            pendingSweep = scheduler.schedule(
                sweepRunnable,
                HANDSHAKE_SWEEP_INTERVAL_MS,
                TimeUnit.MILLISECONDS
            )
        }
    }

    fun shutdown() {
        synchronized(sweepLock) {
            isShutdown = true
            pendingSweep?.cancel(false)
            pendingSweep = null
            sweepScheduler?.shutdownNow()
            sweepScheduler = null
        }
    }

    private companion object {
        const val TAG = "NoiseSessionManager"
        const val HANDSHAKE_SWEEP_INTERVAL_MS = 2_000L
    }
}
