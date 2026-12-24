package com.bitchat.android.wifiaware

import android.util.Log
import com.bitchat.android.service.MeshServiceHolder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where the service stands between start, recovery, stop and panic. Each session has its own
 * generation, by which late callbacks and coroutines notice that their session is over.
 */
internal class WifiAwareServiceState {
    private val panicStopped = AtomicBoolean(false)
    private val recoveryLock = Any()
    private var startRequestedDuringRecovery = false
    private val sessionGeneration = AtomicInteger(0)

    @Volatile
    var isActive = false
        private set

    /** True while the sockets and sessions of an interrupted session are still being released. */
    @Volatile
    var isRecovering = false
        private set

    val generation: Int get() = sessionGeneration.get()

    /** True once [endForPanic] ran, which ends this instance for good. */
    val isPanicStopped: Boolean get() = panicStopped.get()

    fun isPanicSuspended(): Boolean =
        panicStopped.get() ||
            WifiAwareController.isSuspendedForPanic() ||
            MeshServiceHolder.isSuspendedForPanic()

    fun isCurrentSession(generation: Int): Boolean {
        return generation == sessionGeneration.get() && isActive && !isPanicSuspended()
    }

    /** True while [generation] has ended and nothing else has started or stopped since. */
    fun isLastEndedSession(generation: Int): Boolean =
        generation == sessionGeneration.get() && !isActive

    /** Starts a session and returns its generation, or null if there must be no new session now. */
    fun begin(): Int? = synchronized(recoveryLock) {
        if (isPanicSuspended() || isActive) return null
        if (isRecovering) {
            startRequestedDuringRecovery = true
            Log.i(TAG, "Wi-Fi Aware recovery cleanup still in progress; deferring start")
            return null
        }
        isActive = true
        sessionGeneration.incrementAndGet()
    }

    /** Ends the session for a requested stop and returns whether there was one. */
    fun end(): Boolean = synchronized(recoveryLock) {
        val active = isActive
        isActive = false
        sessionGeneration.incrementAndGet()
        startRequestedDuringRecovery = false
        active
    }

    /** Ends this instance for good. Returns false if a panic already did. */
    fun endForPanic(): Boolean {
        if (!panicStopped.compareAndSet(false, true)) return false
        synchronized(recoveryLock) {
            isActive = false
            sessionGeneration.incrementAndGet()
            startRequestedDuringRecovery = false
            isRecovering = false
        }
        return true
    }

    /**
     * Ends the session [generation] and holds back new ones until [finishRecovery]. Returns false
     * if that session is already over.
     */
    fun beginRecovery(generation: Int): Boolean {
        synchronized(recoveryLock) {
            if (!isCurrentSession(generation)) return false
            isRecovering = true
            isActive = false
        }
        return true
    }

    /**
     * Allows new sessions again. Returns the delay after which to restart, or null for no restart.
     * A start requested during the recovery gets its turn even without a [restartDelayMs].
     */
    fun finishRecovery(generation: Int, restartDelayMs: Long?): Long? = synchronized(recoveryLock) {
        val delayMs = restartDelayMs ?: 0L.takeIf { startRequestedDuringRecovery }
        startRequestedDuringRecovery = false
        isRecovering = false
        delayMs.takeIf { generation == sessionGeneration.get() }
    }

    private companion object {
        const val TAG = "WifiAwareServiceState"
    }
}
