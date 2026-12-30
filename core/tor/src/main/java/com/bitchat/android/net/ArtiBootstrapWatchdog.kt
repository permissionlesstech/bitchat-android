package com.bitchat.android.net

import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One-shot startup watchdog. Arti log activity re-arms it and successful bootstrap cancels it,
 * so a healthy background Tor process has no permanent five-second polling coroutine.
 */
internal class ArtiBootstrapWatchdog(
    private val scope: CoroutineScope,
    private val status: TorStatusPublisher,
    private val lastLogTime: AtomicLong,
    private val lifecycleState: () -> ArtiLifecycleState,
    private val startNumber: () -> Int,
    private val launchRestart: (isStillNeeded: () -> Boolean) -> Unit
) {
    private var inactivityJob: Job? = null

    fun arm() {
        inactivityJob?.cancel()
        if (lifecycleState() != ArtiLifecycleState.RUNNING || status.current.bootstrapPercent >= 100) {
            inactivityJob = null
            return
        }
        val watched = startNumber()
        inactivityJob = scope.launch {
            delay(ArtiTorManager.INACTIVITY_TIMEOUT_MS)
            val timeSinceLastActivity = System.currentTimeMillis() - lastLogTime.get()
            if (
                timeSinceLastActivity >= ArtiTorManager.INACTIVITY_TIMEOUT_MS &&
                status.current.mode == TorMode.ON &&
                status.current.bootstrapPercent < 100 &&
                lifecycleState() == ArtiLifecycleState.RUNNING
            ) {
                Log.w(TAG, "Bootstrap inactivity detected (${timeSinceLastActivity}ms), restarting Arti")
                launchRestart { startNumber() == watched && status.current.bootstrapPercent < 100 }
            }
        }
    }

    fun stop() {
        inactivityJob?.cancel()
        inactivityJob = null
    }

    private companion object {
        const val TAG = "ArtiTorManager"
    }
}
