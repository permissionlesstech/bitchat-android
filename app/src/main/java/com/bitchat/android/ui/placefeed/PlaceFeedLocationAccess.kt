package com.bitchat.android.ui.placefeed

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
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
import com.bitchat.android.R
import com.bitchat.android.geohash.LocationChannelManager

/** What still stands between the user and nearby cells, for the "Use my location" row. */
internal enum class PlaceFeedLocationBlocker(@StringRes val description: Int) {
    /** Nothing the system needs: tapping asks for permission or turns the app toggle on. */
    NONE(R.string.place_feed_enable_location_desc),

    /** Runtime permission was denied without "ask again"; only app settings can grant it. */
    PERMISSION_BLOCKED(R.string.open_settings),

    /** Permission is granted but device location is off. */
    SYSTEM_LOCATION_OFF(R.string.open_location_settings)
}

@Immutable
internal class PlaceFeedLocationAccess(
    val blocker: PlaceFeedLocationBlocker,
    val request: () -> Unit
)

internal val LocationPermissions = arrayOf(
    Manifest.permission.ACCESS_COARSE_LOCATION,
    Manifest.permission.ACCESS_FINE_LOCATION
)

/**
 * The "Use my location" flow, shared with the location sheet: runtime permission first
 * (or app settings once it is permanently denied), then system location, and the app's own
 * location toggle only once permission is actually granted. State is re-synced on every resume
 * while it is shown, so returning from Settings picks up what changed there.
 *
 * Location is only requested after the user taps the row; resuming never starts it on its own.
 */
@Composable
internal fun rememberPlaceFeedLocationAccess(
    locationManager: LocationChannelManager
): PlaceFeedLocationAccess {
    val context = LocalContext.current
    val permissionState by locationManager.permissionState.collectAsStateWithLifecycle()
    val systemLocationEnabled by locationManager.systemLocationEnabled.collectAsStateWithLifecycle()

    // The user tapped "Use my location" and the flow is waiting on a system screen.
    var wantsLocation by rememberSaveable { mutableStateOf(false) }
    // The last request was denied with "don't ask again": only app settings can grant it now.
    var permissionBlocked by rememberSaveable { mutableStateOf(false) }

    /** Permission is granted: turn the app toggle on, then make sure system location is too. */
    fun continueWithPermission() {
        // Requests a one-shot fix itself when system location is already on.
        locationManager.enableLocationServices()
        if (locationManager.systemLocationEnabled.value) {
            wantsLocation = false
        } else {
            openLocationSourceSettings(context)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (locationManager.syncPermissionState() == LocationChannelManager.PermissionState.AUTHORIZED) {
            permissionBlocked = false
            continueWithPermission()
        } else {
            wantsLocation = false
            // Denied and the system will no longer show the dialog: send the next tap to settings.
            permissionBlocked = context.findActivity()?.let { activity ->
                LocationPermissions.none {
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
                }
            } ?: false
        }
    }

    LifecycleResumeEffect(systemLocationEnabled) {
        val currentPermission = locationManager.syncPermissionState()
        if (currentPermission == LocationChannelManager.PermissionState.AUTHORIZED) {
            permissionBlocked = false
            if (wantsLocation) {
                // Back from app or location settings with the missing piece in place.
                locationManager.enableLocationServices()
                if (systemLocationEnabled) wantsLocation = false
            }
        }
        onPauseOrDispose { }
    }

    val blocker = when {
        permissionState != LocationChannelManager.PermissionState.AUTHORIZED ->
            if (permissionBlocked) PlaceFeedLocationBlocker.PERMISSION_BLOCKED else PlaceFeedLocationBlocker.NONE
        !systemLocationEnabled -> PlaceFeedLocationBlocker.SYSTEM_LOCATION_OFF
        else -> PlaceFeedLocationBlocker.NONE
    }

    return PlaceFeedLocationAccess(blocker) {
        wantsLocation = true
        when {
            locationManager.syncPermissionState() == LocationChannelManager.PermissionState.AUTHORIZED ->
                continueWithPermission()
            permissionBlocked -> openAppDetailsSettings(context)
            else -> permissionLauncher.launch(LocationPermissions)
        }
    }
}

internal fun openAppDetailsSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }
    startSettings(context, intent)
}

internal fun openLocationSourceSettings(context: Context) {
    startSettings(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
}

private fun startSettings(context: Context, intent: Intent) {
    if (context.findActivity() == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Log.w("PlaceFeedLocation", "No settings screen for ${intent.action}", e)
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
