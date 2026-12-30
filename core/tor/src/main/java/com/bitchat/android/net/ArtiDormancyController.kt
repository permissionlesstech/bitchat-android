package com.bitchat.android.net

import info.guardianproject.arti.ArtiProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Lets Arti rest while the app is in the background, and wakes it up again. */
internal class ArtiDormancyController(
    private val scope: CoroutineScope,
    private val backgroundDormantDelayMs: Long,
    private val currentProxy: () -> ArtiProxy?,
    private val isProxyEnabled: () -> Boolean
) {
    private val dormantLock = Any()
    private var dormantJob: Job? = null
    @Volatile
    private var isAppInBackground = false
    @Volatile
    private var artiDormantApplied = false

    fun onAppBackgroundStateChanged(inBackground: Boolean) {
        synchronized(dormantLock) {
            isAppInBackground = inBackground
            syncDormantModeLocked()
        }
    }

    fun onProxyStopping() {
        synchronized(dormantLock) {
            dormantJob?.cancel()
            dormantJob = null
            artiDormantApplied = false
        }
    }

    /**
     * Keep Arti in `DormantMode::Normal` while foregrounded or bootstrapping, and transition to
     * `DormantMode::Soft` after [backgroundDormantDelayMs] once backgrounded and fully running.
     * All state checks and `proxy.setDormant(...)` calls are serialized under [dormantLock] so a
     * delayed background timer cannot apply `Soft` after a foreground wake has applied `Normal`.
     */
    fun syncDormantMode() {
        synchronized(dormantLock) {
            syncDormantModeLocked()
        }
    }

    private fun syncDormantModeLocked() {
        dormantJob?.cancel()
        dormantJob = null

        val proxy = currentProxy() ?: return
        if (!isAppInBackground) {
            if (artiDormantApplied) {
                artiDormantApplied = false
                proxy.setDormant(false)
            }
            return
        }

        if (!isProxyEnabled() || artiDormantApplied) {
            return
        }

        val scheduledJob = scope.launch {
            if (backgroundDormantDelayMs > 0L) {
                delay(backgroundDormantDelayMs)
            }
            synchronized(dormantLock) {
                if (isAppInBackground && isProxyEnabled() && !artiDormantApplied) {
                    artiDormantApplied = true
                    currentProxy()?.setDormant(true)
                }
            }
        }
        dormantJob = scheduledJob
    }
}
