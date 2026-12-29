package com.bitchat.android.ui.placefeed

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.onboarding.LocationPermission
import com.bitchat.android.onboarding.PreciseLocationPermission
import com.bitchat.android.onboarding.rememberPermissionRequester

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
    /** Only approximate access was granted, which can be a neighborhood or two off. */
    val isApproximate: Boolean,
    val request: () -> Unit,
    val requestPrecise: () -> Unit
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

    val permission = rememberPermissionRequester(LocationPermission, anyOf = true) { granted ->
        locationManager.syncPermissionState()
        if (granted) continueWithPermission() else wantsLocation = false
    }
    val precise = rememberPermissionRequester(PreciseLocationPermission) { granted ->
        if (granted) locationManager.refreshChannels()
    }

    LifecycleResumeEffect(systemLocationEnabled) {
        // Read now rather than waiting on the broadcast, which can arrive after the resume.
        val systemEnabled = locationManager.syncSystemLocationState()
        val currentPermission = locationManager.syncPermissionState()
        if (currentPermission == LocationChannelManager.PermissionState.AUTHORIZED) {
            if (wantsLocation) {
                // Back from app or location settings with the missing piece in place.
                locationManager.enableLocationServices()
                if (systemEnabled) wantsLocation = false
            }
        }
        onPauseOrDispose { }
    }

    val blocker = when {
        permissionState != LocationChannelManager.PermissionState.AUTHORIZED ->
            if (permission.isBlocked) PlaceFeedLocationBlocker.PERMISSION_BLOCKED else PlaceFeedLocationBlocker.NONE
        !systemLocationEnabled -> PlaceFeedLocationBlocker.SYSTEM_LOCATION_OFF
        else -> PlaceFeedLocationBlocker.NONE
    }

    return PlaceFeedLocationAccess(
        blocker = blocker,
        isApproximate = permission.isGranted && !precise.isGranted,
        request = {
            wantsLocation = true
            if (locationManager.syncPermissionState() == LocationChannelManager.PermissionState.AUTHORIZED) {
                continueWithPermission()
            } else {
                permission.request()
            }
        },
        requestPrecise = precise::request
    )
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

internal fun startSettings(context: Context, intent: Intent) {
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
