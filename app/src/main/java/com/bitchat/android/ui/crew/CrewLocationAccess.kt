package com.bitchat.android.ui.crew

import android.Manifest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.onboarding.LocationPermission
import com.bitchat.android.onboarding.PreciseLocationPermission
import com.bitchat.android.onboarding.isGranted
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.placefeed.openLocationSourceSettings

/** What keeps Crew Mode from reading the location, in the order the user resolves it. */
internal enum class CrewLocationBlocker {
    NONE,
    NEEDS_PERMISSION,
    PERMISSION_BLOCKED,

    /**
     * Only approximate access was granted. It is a kilometer or two off, and Android refreshes it
     * every few minutes at best, so a live pin would be wrong and then vanish.
     */
    NEEDS_PRECISE,
    PRECISE_BLOCKED,
    SYSTEM_OFF
}

@Immutable
internal class CrewLocationAccess(
    val blocker: CrewLocationBlocker,
    /** Resolves [blocker]: asks for permission, or opens the settings screen that can. */
    val request: () -> Unit
)

/**
 * Location access for Crew Mode: the runtime permission, for precise location (or app settings
 * once it is permanently denied), then device location.
 *
 * Sending needs the per-group share switch. The radar shows us while someone else shares (see
 * [com.bitchat.android.groups.CrewLocationConsent]). This never turns on the app's location
 * channels and never reads the location itself. State is re-synced on every resume, so
 * returning from Settings picks up what changed there.
 */
@Composable
internal fun rememberCrewLocationAccess(locationManager: LocationChannelManager): CrewLocationAccess {
    val context = LocalContext.current
    val systemLocationOn by locationManager.systemLocationEnabled.collectAsStateWithLifecycle()

    fun openSystemLocation() {
        if (!locationManager.systemLocationEnabled.value) openLocationSourceSettings(context)
    }

    val permission = rememberPermissionRequester(LocationPermission, anyOf = true) { granted ->
        locationManager.syncPermissionState()
        // An approximate grant is not the end of it, but asking again right away would nag.
        if (granted && context.isGranted(Manifest.permission.ACCESS_FINE_LOCATION)) openSystemLocation()
    }
    val precise = rememberPermissionRequester(PreciseLocationPermission) { granted ->
        if (granted) openSystemLocation()
    }

    LifecycleResumeEffect(Unit) {
        locationManager.syncSystemLocationState()
        locationManager.syncPermissionState()
        onPauseOrDispose { }
    }

    return CrewLocationAccess(
        blocker = when {
            permission.isBlocked -> CrewLocationBlocker.PERMISSION_BLOCKED
            !permission.isGranted -> CrewLocationBlocker.NEEDS_PERMISSION
            precise.isBlocked -> CrewLocationBlocker.PRECISE_BLOCKED
            !precise.isGranted -> CrewLocationBlocker.NEEDS_PRECISE
            !systemLocationOn -> CrewLocationBlocker.SYSTEM_OFF
            else -> CrewLocationBlocker.NONE
        },
        request = {
            when {
                !permission.isGranted -> permission.request()
                !precise.isGranted -> precise.request()
                else -> openSystemLocation()
            }
        }
    )
}
