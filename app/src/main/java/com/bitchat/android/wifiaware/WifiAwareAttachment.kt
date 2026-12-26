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
    private val awareManager: WifiAwareManager?,
    private val state: WifiAwareServiceState,
    private val sessions: WifiAwareSessions,
    private val discovery: WifiAwareDiscovery,
    private val onPermissionLost: (generation: Int) -> Unit,
    private val onSessionLost: (generation: Int, restartDelayMs: Long) -> Unit
) {
    private val consecutiveAttachFailures = AtomicInteger(0)

    /** Null, with the reason logged, while Wi-Fi Aware cannot or must not be used. */
    fun findManager(): WifiAwareManager? {
        if (!WifiAwareSupport.hasDiscoveryPermission(context)) {
            Log.i(TAG, "Wi-Fi Aware discovery permission unavailable; not starting")
            return null
        }
        if (!WifiAwareController.enabled.value) {
            Log.i(TAG, "Wi-Fi Aware transport disabled by debug settings; not starting")
            return null
        }
        val supportStatus = WifiAwareSupport.evaluate(context)
        if (!supportStatus.supported) {
            Log.i(TAG, "Wi-Fi Aware unsupported on this device; not starting (${supportStatus.reason})")
            return null
        }
        if (!supportStatus.available) {
            Log.i(TAG, "Wi-Fi Aware unavailable right now; not starting (${supportStatus.reason})")
            return null
        }
        val manager = awareManager
        if (manager == null || !manager.isAvailable) {
            Log.w(TAG, "Wi-Fi Aware manager unavailable; not starting")
            return null
        }
        return manager
    }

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
