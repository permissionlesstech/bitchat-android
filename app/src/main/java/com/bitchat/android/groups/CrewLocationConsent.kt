package com.bitchat.android.groups

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow

/**
 * Decides when Crew Mode may read the device location, which it does on this device only:
 * - while we share our live location with some group, Crew Mode's own consent; or
 * - while a crew radar is shown and the app's location setting is on, the one the location
 *   channels sheet turns on, to centre the radar on us. What is read for this is never sent:
 *   only a share sends pins.
 *
 * Never while the app is suspended after a panic wipe. As soon as neither consent holds, reading
 * stops and the last fix is forgotten.
 */
internal class CrewLocationConsent(
    /** The locator, if it was created. */
    private val locator: () -> CrewPinLocator?,
    private val isSharing: () -> Boolean,
    /** The app's location setting. */
    private val appLocationOn: () -> Boolean,
    private val isSuspended: () -> Boolean,
    /** Whether runtime permission and device location are both currently enabled. */
    private val canUseDeviceLocation: () -> Boolean = { true }
) {
    private val viewers = AtomicInteger(0)

    val allowsReading: Boolean
        get() = !isSuspended() &&
            canUseDeviceLocation() &&
            (isSharing() || (viewers.get() > 0 && appLocationOn()))

    /** Allows or revokes reading to match the consent. */
    fun sync() {
        locator()?.setAllowed(allowsReading)
    }

    /**
     * The app's location setting changed, or its access was cut because the permission or
     * device location went away. Forgets what was read for the radar at once, and also
     * revokes a share when hardware access itself was lost.
     */
    fun onAppLocationChanged() {
        if (!isSharing() || !canUseDeviceLocation()) locator()?.setAllowed(false)
        sync()
    }

    /**
     * Our own position for the radar while collected: the latest fix at most [MAX_FIX_AGE_MS]
     * old, or null. Reads only while [allowsReading], and stops when the last collector is
     * gone, unless some group shares.
     */
    fun ownPosition(create: () -> CrewPinLocator): Flow<CrewFix?> = flow {
        val current = create()
        viewers.incrementAndGet()
        try {
            while (true) {
                sync()
                if (allowsReading) current.startUpdates(CrewPinSharer.UPDATE_INTERVAL_MS)
                emit(current.recentFix(MAX_FIX_AGE_MS))
                delay(POLL_MS)
            }
        } finally {
            viewers.decrementAndGet()
            sync()
        }
    }.distinctUntilChanged()

    companion object {
        /** An older fix no longer says where we are. */
        const val MAX_FIX_AGE_MS = 60_000L
        private const val POLL_MS = 2_000L
    }
}
