package com.bitchat.android.groups.crew

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow

/**
 * Decides when Crew Mode may read the device location, which it does on this device only:
 * - while we share our live location with some group, Crew Mode's own consent; or
 * - for a moment, to say in a beacon where we are, or where we were when we heard one, after the
 *   user turned that on; see [readOnce]; or
 * - while a crew radar is shown that wants our position, to centre it on us: on the phone while
 *   someone else in the group is on it, on the watch while the user chose to show it. What is
 *   read for this is never sent.
 *
 * Neither depends on the app's location channels.
 *
 * Never while the app is suspended after a panic wipe. As soon as neither consent holds, reading
 * stops and the last fix is forgotten.
 */
class CrewLocationConsent(
    /** The locator, if it was created. */
    private val locator: () -> CrewPinLocator?,
    private val isSharing: () -> Boolean,
    private val isSuspended: () -> Boolean,
    /** Whether runtime permission and device location are both currently enabled. */
    private val canUseDeviceLocation: () -> Boolean = { true }
) {
    /** For each radar shown, whether it wants our position right now. */
    private val viewers = CopyOnWriteArrayList<() -> Boolean>()
    private val readers = AtomicInteger(0)

    val allowsReading: Boolean
        get() = !isSuspended() &&
            canUseDeviceLocation() &&
            (isSharing() || readers.get() > 0 || isShownOnRadar)

    /** Whether a radar is shown that wants our position, and so a precise one. */
    val isShownOnRadar: Boolean get() = viewers.any { it() }

    /** Allows or revokes reading to match the consent; revoking forgets what was read. */
    fun sync() {
        locator()?.setAllowed(allowsReading)
    }

    /** Allows [read] to use the locator until it returns, whether or not anything else does. */
    suspend fun <T> readOnce(read: suspend () -> T): T {
        readers.incrementAndGet()
        try {
            sync()
            return read()
        } finally {
            readers.decrementAndGet()
            sync()
        }
    }

    /**
     * Our own position for the radar while collected: the latest fix at most [MAX_FIX_AGE_MS]
     * old, or null. Reads only while [allowsReading], and stops when the last collector is
     * gone, unless some group shares. [isWanted] says whether this radar shows us.
     */
    fun ownPosition(isWanted: () -> Boolean, create: () -> CrewPinLocator): Flow<CrewFix?> = flow {
        val current = create()
        viewers += isWanted
        try {
            while (true) {
                sync()
                // A share that runs sets the pace itself, but may spare the GPS until it knows that
                // this radar is shown. Without one, this one sets it.
                val isPacedByShare = isSharing() && current.isUpdating &&
                    !(current.isSavingPower && isShownOnRadar)
                if (allowsReading && !isPacedByShare) {
                    current.startUpdates(CrewPinSharer.UPDATE_INTERVAL_MS)
                }
                emit(current.recentFix(MAX_FIX_AGE_MS))
                delay(POLL_MS)
            }
        } finally {
            viewers -= isWanted
            sync()
        }
    }.distinctUntilChanged()

    companion object {
        /** An older fix no longer says where we are. */
        const val MAX_FIX_AGE_MS = 90_000L
        private const val POLL_MS = 2_000L
    }
}
