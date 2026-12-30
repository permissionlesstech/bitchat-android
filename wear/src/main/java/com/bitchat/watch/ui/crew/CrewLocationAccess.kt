package com.bitchat.watch.ui.crew

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.groups.crew.hasPreciseLocationPermission
import com.bitchat.android.groups.crew.isSystemLocationEnabled

/** What keeps the watch from reading its location, and the word for doing something about it. */
internal enum class CrewLocationBlocker(val action: String) {
    NEEDS_PERMISSION("Allow location"),

    /** Refused for good: only the system's settings can change it. */
    PERMISSION_BLOCKED("Open settings"),
    SYSTEM_OFF("Turn on location")
}

internal class CrewLocationAccess(
    /** Null while nothing is in the way. */
    val blocker: CrewLocationBlocker?,
    /** Takes the next step to the location: the permission first, then the system's switch. */
    val request: () -> Unit
)

/**
 * Whether the location can be read. Nothing is asked for until [CrewLocationAccess.request]: a
 * radar that only shows others needs no location.
 */
@Composable
internal fun rememberCrewLocationAccess(): CrewLocationAccess {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var blocker by remember { mutableStateOf(blockerNow(context, isRefused = false)) }
    var isRefused by rememberSaveable { mutableStateOf(false) }
    fun sync() {
        val next = blockerNow(context, isRefused)
        if (next == blocker) return
        blocker = next
        // Makes Crew Mode look at its access again. The gate itself stays closed: it is for location
        // channels, which the watch does not have.
        LiveLocationPrivacyGate.update(false)
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        isRefused = !hasPreciseLocationPermission(context) &&
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) == false
        sync()
        if (blocker == CrewLocationBlocker.SYSTEM_OFF) openLocationSettings(context)
    }
    LifecycleResumeEffect(Unit) {
        sync()
        onPauseOrDispose { }
    }
    return CrewLocationAccess(blocker) {
        when (blocker) {
            // Android gives the precise location only together with the approximate one.
            CrewLocationBlocker.NEEDS_PERMISSION -> launcher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
            CrewLocationBlocker.PERMISSION_BLOCKED -> openAppSettings(context)
            CrewLocationBlocker.SYSTEM_OFF -> openLocationSettings(context)
            null -> Unit
        }
    }
}

private fun blockerNow(context: Context, isRefused: Boolean): CrewLocationBlocker? = when {
    !hasPreciseLocationPermission(context) ->
        if (isRefused) CrewLocationBlocker.PERMISSION_BLOCKED else CrewLocationBlocker.NEEDS_PERMISSION
    !isSystemLocationEnabled(context) -> CrewLocationBlocker.SYSTEM_OFF
    else -> null
}

private fun openLocationSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
}

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        )
    }
}
