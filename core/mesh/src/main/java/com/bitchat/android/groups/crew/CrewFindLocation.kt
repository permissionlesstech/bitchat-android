package com.bitchat.android.groups.crew

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The location for beacons and reports: a single fix now and then, rather than the constant updates
 * of a live share. Uses what Crew Mode reads anyway where it can. Memory only.
 */
internal class CrewFindLocation(
    private val consent: CrewLocationConsent,
    private val locator: () -> CrewPinLocator,
    private val canUseDeviceLocation: () -> Boolean,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime
) {
    private val reading = Mutex()

    @Volatile
    private var last: CrewFix? = null

    @Volatile
    private var triedAtMs: Long? = null

    /**
     * The newest position we have, if it is at most [MAX_AGE_MS] old. None once the location is off
     * or not permitted, as that also says not to send where we were.
     */
    fun known(): KnownPosition? {
        if (!canUseDeviceLocation()) {
            forget()
            return null
        }
        val fix = listOfNotNull(last, locator().recentFix(MAX_AGE_MS)).maxByOrNull { it.elapsedRealtimeMs }
            ?: return null
        val ageMs = (elapsedMs() - fix.elapsedRealtimeMs).coerceAtLeast(0)
        if (ageMs > MAX_AGE_MS) return null
        return CrewFindPosition.of(fix)?.let { KnownPosition(it, ageMs) }
    }

    /**
     * Makes [known] at most [maxAgeMs] old, if it can. Tries only that often too, so that a device
     * without a view of the sky does not search for one all the time. Returns whether it is new.
     */
    suspend fun refresh(maxAgeMs: Long): Boolean = reading.withLock {
        val nowMs = elapsedMs()
        if (known().let { it != null && it.ageMs <= maxAgeMs }) return false
        if (triedAtMs?.let { nowMs - it < maxAgeMs } == true || !canUseDeviceLocation()) return false
        triedAtMs = nowMs
        val found = consent.readOnce { locator().freshFix() } as? CrewFixResult.Found ?: return false
        last = found.fix
        true
    }

    fun forget() {
        last = null
        triedAtMs = null
    }

    companion object {
        /** Older than this, a position no longer says where someone is. */
        const val MAX_AGE_MS = 15 * 60_000L

        /** How often a findable device reads its own location. */
        const val OWN_INTERVAL_MS = 5 * 60_000L

        /** How old a helper's position may be when it hears a beacon. */
        const val HELPER_MAX_AGE_MS = 60_000L
    }
}

/**
 * Whether finding reads the location while the app is closed, for the foreground services, which
 * must say so to the system. Known without opening the key store that holds the groups.
 */
object CrewFindForegroundState {
    private val _usesLocation = MutableStateFlow(false)
    val usesLocation: StateFlow<Boolean> = _usesLocation.asStateFlow()

    fun update(usesLocation: Boolean) {
        _usesLocation.value = usesLocation
    }
}
