package com.bitchat.android.panic

import android.content.Context
import android.util.Log
import com.bitchat.android.identity.SecureIdentityStateManager

data class StartupWipeResult(
    val foundPending: Boolean,
    val markerClear: Boolean,
    val wipeResult: WipeResult? = null
)

/**
 * Runs at the very beginning of `Application.onCreate()` (before Hilt injection, Tor, Nostr,
 * SQLite, or foreground services) to finish any panic wipe interrupted by a kill or power loss.
 *
 * When a pending wipe still fails to confirm on relaunch, sets [isIncompleteOnLaunch] instead of
 * throwing inside `Application.onCreate()` (which would trap Android in a crash loop), allowing
 * `MainActivity` to present a fail-closed recovery screen with a Retry Wipe action while keeping
 * all transports and identity stores stopped.
 */
object StartupWipe {
    private const val TAG = "StartupWipe"

    @Volatile
    var isIncompleteOnLaunch: Boolean = false
        private set

    fun finishPendingWipe(
        context: Context,
        wipe: (Context) -> WipeResult = { SandboxWipe.wipe(it) }
    ): StartupWipeResult {
        if (!PanicMarker.isPending(context)) {
            isIncompleteOnLaunch = false
            return StartupWipeResult(foundPending = false, markerClear = true)
        }

        Log.w(TAG, "Pending panic marker detected on startup; finishing sandbox wipe")
        PanicMarker.markSavedScreensStale(context)

        val result = SecureIdentityStateManager.excludingOtherThreads {
            wipe(context)
        }
        val markerClear = if (result.confirmed) {
            PanicMarker.clearPending(context)
        } else {
            false
        }

        if (markerClear) {
            isIncompleteOnLaunch = false
            PanicOutcome.record(context, PanicOutcome.COMPLETE)
        } else {
            isIncompleteOnLaunch = true
            PanicOutcome.record(context, PanicOutcome.INCOMPLETE)
            Log.e(TAG, "Pending panic wipe could not be confirmed on startup; entering fail-closed recovery")
        }

        return StartupWipeResult(
            foundPending = true,
            markerClear = markerClear,
            wipeResult = result
        )
    }

    fun takeStaleSavedScreens(context: Context): Boolean =
        PanicMarker.takeSavedScreensStale(context)

    fun replayCleanups(cleanups: Collection<PanicCleanup>): Boolean {
        var allConfirmed = true
        for (cleanup in cleanups) {
            val ok = runCatching { cleanup.clear() }.getOrDefault(false)
            if (!ok) allConfirmed = false
        }
        return allConfirmed
    }

    fun resetForTest() {
        isIncompleteOnLaunch = false
    }
}
