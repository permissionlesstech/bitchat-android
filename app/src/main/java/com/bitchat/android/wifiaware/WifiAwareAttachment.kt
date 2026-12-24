package com.bitchat.android.wifiaware

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

/** Attaches to Wi-Fi Aware, starts discovery on the session, and reports when either is lost. */
internal class WifiAwareAttachment(
    private val context: Context,
    private val state: WifiAwareServiceState,
    private val sessions: WifiAwareSessions,
    private val discovery: WifiAwareDiscovery,
    private val onPermissionLost: (generation: Int) -> Unit,
    private val onSessionLost: (generation: Int, restartDelayMs: Long) -> Unit
) {
    private val consecutiveAttachFailures = AtomicInteger(0)

    /** The answer arrives on the main thread. Throws when the permission is already gone. */
    @SuppressLint("MissingPermission")
    fun attach(manager: WifiAwareManager, generation: Int) {
        manager.attach(Callback(generation), Handler(Looper.getMainLooper()))
    }

    private inner class Callback(private val generation: Int) : AttachCallback() {
        override fun onAttached(session: WifiAwareSession) {
            if (!state.isCurrentSession(generation)) {
                session.close()
                return
            }
            sessions.aware = session
            consecutiveAttachFailures.set(0)
            if (!WifiAwareSupport.hasDiscoveryPermission(context)) {
                onPermissionLost(generation)
                return
            }
            Log.i(TAG, "Wi-Fi Aware attached; starting publish & subscribe")
            try {
                discovery.start(session, generation)
            } catch (_: SecurityException) {
                onPermissionLost(generation)
            }
        }

        override fun onAttachFailed() {
            if (!state.isCurrentSession(generation)) return
            if (!WifiAwareSupport.hasDiscoveryPermission(context)) {
                onPermissionLost(generation)
                return
            }
            Log.e(TAG, "Wi-Fi Aware attach failed")
            val retryDelayMs = WifiAwareMeshService.attachRetryDelayMs(consecutiveAttachFailures.incrementAndGet())
            onSessionLost(generation, retryDelayMs)
            if (WifiAwareController.enabled.value) {
                WifiAwareController.restartIfStillEnabled(retryDelayMs)
            }
        }

        override fun onAwareSessionTerminated() {
            if (!state.isCurrentSession(generation)) return
            Log.e(TAG, "Wi-Fi Aware session terminated unexpectedly")
            sessions.aware = null
            val shouldRestart = WifiAwareController.enabled.value
            onSessionLost(generation, WifiAwareMeshService.RECOVERY_RESTART_DELAY_MS)
            if (shouldRestart) {
                WifiAwareController.restartIfStillEnabled(3000)
            }
        }
    }

    private companion object {
        const val TAG = "WifiAwareAttachment"
    }
}
