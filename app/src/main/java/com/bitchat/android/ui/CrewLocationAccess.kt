package com.bitchat.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.ui.placefeed.LocationPermissions
import com.bitchat.android.ui.placefeed.findActivity
import com.bitchat.android.ui.placefeed.openAppDetailsSettings
import com.bitchat.android.ui.placefeed.openLocationSourceSettings

/** What keeps live sharing from reading the location, in the order the user resolves it. */
internal enum class CrewLocationBlocker { NONE, NEEDS_PERMISSION, PERMISSION_BLOCKED, SYSTEM_OFF }

@Immutable
internal class CrewLocationAccess(
    val blocker: CrewLocationBlocker,
    /** Resolves [blocker]: asks for permission, or opens the settings screen that can. */
    val request: () -> Unit
)

/**
 * Location access for Crew Mode: the runtime permission (or app settings once it is permanently
 * denied), then device location.
 *
 * Sending needs the per-group share switch; the radar may also read our position on the device
 * while the app's location setting is on (see [com.bitchat.android.groups.CrewLocationConsent]).
 * This never turns on the app's location channels and never reads the location itself. State is re-synced on every resume, so
 * returning from Settings picks up what changed there.
 */
@Composable
internal fun rememberCrewLocationAccess(locationManager: LocationChannelManager): CrewLocationAccess {
    val context = LocalContext.current
    val permissionState by locationManager.permissionState.collectAsStateWithLifecycle()
    val systemLocationOn by locationManager.systemLocationEnabled.collectAsStateWithLifecycle()

    // The last request was denied with "don't ask again": only app settings can grant it now.
    var permissionBlocked by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (locationManager.syncPermissionState() == LocationChannelManager.PermissionState.AUTHORIZED) {
            permissionBlocked = false
            if (!locationManager.systemLocationEnabled.value) openLocationSourceSettings(context)
        } else {
            permissionBlocked = context.findActivity()?.let { activity ->
                LocationPermissions.none {
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
                }
            } ?: false
        }
    }

    LifecycleResumeEffect(Unit) {
        locationManager.syncSystemLocationState()
        if (locationManager.syncPermissionState() == LocationChannelManager.PermissionState.AUTHORIZED) {
            permissionBlocked = false
        }
        onPauseOrDispose { }
    }

    val blocker = when {
        permissionState != LocationChannelManager.PermissionState.AUTHORIZED ->
            if (permissionBlocked) CrewLocationBlocker.PERMISSION_BLOCKED
            else CrewLocationBlocker.NEEDS_PERMISSION
        !systemLocationOn -> CrewLocationBlocker.SYSTEM_OFF
        else -> CrewLocationBlocker.NONE
    }

    return CrewLocationAccess(blocker) {
        when {
            locationManager.syncPermissionState() == LocationChannelManager.PermissionState.AUTHORIZED ->
                if (!locationManager.systemLocationEnabled.value) openLocationSourceSettings(context)
            permissionBlocked -> openAppDetailsSettings(context)
            else -> permissionLauncher.launch(LocationPermissions)
        }
    }
}
