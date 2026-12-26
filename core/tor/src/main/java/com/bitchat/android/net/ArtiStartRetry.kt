package com.bitchat.android.net

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Plans another attempt after a failed start, each time after a longer delay. */
internal class ArtiStartRetry(
    private val scope: CoroutineScope,
    private val startNumber: () -> Int,
    private val launchRestart: (isStillNeeded: () -> Boolean) -> Unit
) {
    @Volatile
    private var startRetryDelayMs = ArtiTorManager.FIRST_START_RETRY_MS
    @Volatile
    private var startRetryJob: Job? = null

    fun resetDelay() {
        startRetryDelayMs = ArtiTorManager.FIRST_START_RETRY_MS
    }

    /**
     * There is no last attempt: nothing else would bring Tor back, and traffic stays blocked for as
     * long as Tor is wanted but not running. Call only while holding the mutex that guards starts.
     */
    fun schedule() {
        val delayMs = startRetryDelayMs
        startRetryDelayMs = (delayMs * 2).coerceAtMost(ArtiTorManager.MAX_START_RETRY_MS)
        Log.w(TAG, "Trying to start Arti again in ${delayMs}ms")
        val failed = startNumber()
        startRetryJob?.cancel()
        startRetryJob = scope.launch {
            delay(delayMs)
            launchRestart { startNumber() == failed }
        }
    }

    fun cancel() {
        startRetryJob?.cancel()
        startRetryJob = null
    }

    private companion object {
        const val TAG = "ArtiTorManager"
    }
}
