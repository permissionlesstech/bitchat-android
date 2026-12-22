package com.bitchat.android.service

import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/**
 * Defers [MeshForegroundService.start] until the host [Lifecycle] is at least `STARTED`, and
 * automatically retries on `onStart` whenever an earlier launch was deferred or rejected.
 */
class ForegroundServiceStartRetry(
    private val lifecycle: Lifecycle,
    private val startService: () -> Boolean
) : DefaultLifecycleObserver {

    companion object {
        private const val TAG = "ForegroundServiceRetry"
    }

    var isPending: Boolean = false
        private set

    fun requestStart() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            isPending = true
            Log.i(TAG, "Deferring foreground mesh service start until activity is started")
            return
        }

        try {
            isPending = !startService()
        } catch (e: Exception) {
            isPending = true
            Log.w(TAG, "Unable to start foreground mesh service; will retry when activity is started", e)
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        if (isPending) {
            requestStart()
        }
    }
}
