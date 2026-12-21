package com.bitchat.android.onboarding

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.edit
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.bitchat.android.ui.placefeed.findActivity
import com.bitchat.android.ui.placefeed.openAppDetailsSettings

internal val MicrophonePermission = listOf(Manifest.permission.RECORD_AUDIO)
internal val CameraPermission = listOf(Manifest.permission.CAMERA)

/** Android lets the user grant either; ask with `anyOf`, as most features work with both. */
internal val LocationPermission = listOf(
    Manifest.permission.ACCESS_COARSE_LOCATION,
    Manifest.permission.ACCESS_FINE_LOCATION
)

/** Upgrades approximate access to precise. Android requires asking for the two together. */
internal val PreciseLocationPermission = LocationPermission.reversed()

/**
 * Asks for [permissions] from the feature that needs them. After repeated denials Android stops
 * showing its dialog, so [request] opens the app's settings instead of doing nothing.
 */
@Stable
internal class PermissionRequester(
    private val context: Context,
    val permissions: List<String>,
    /** One of [permissions] is enough. */
    private val anyOf: Boolean = false
) {
    private val prefs = context.getSharedPreferences("bitchat_permissions", Context.MODE_PRIVATE)
    private val blockedKey = "blocked_${permissions.firstOrNull()}"

    internal var launch: (Array<String>) -> Unit = {}

    var isGranted by mutableStateOf(false)
        private set

    /** Only app settings can grant the permission now. */
    var isBlocked by mutableStateOf(false)
        private set

    init {
        refresh()
    }

    fun request() {
        refresh()
        if (isBlocked) openAppDetailsSettings(context) else launch(permissions.toTypedArray())
    }

    internal fun refresh() {
        isGranted = if (anyOf) permissions.any(context::isGranted) else permissions.all(context::isGranted)
        // Once granted, or while Android would still show its dialog, an earlier block is over.
        rememberBlocked(!isGranted && !canAskAgain() && prefs.getBoolean(blockedKey, false))
    }

    internal fun onResult() {
        refresh()
        // Denied without a rationale left to show: Android will not bring the dialog back.
        if (!isGranted && !canAskAgain()) rememberBlocked(true)
    }

    private fun canAskAgain(): Boolean = context.findActivity()?.let { activity ->
        permissions.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    } ?: false

    private fun rememberBlocked(blocked: Boolean) {
        isBlocked = blocked
        if (prefs.getBoolean(blockedKey, false) != blocked) prefs.edit { putBoolean(blockedKey, blocked) }
    }
}

@Composable
internal fun rememberPermissionRequester(
    permissions: List<String>,
    anyOf: Boolean = false,
    onResult: (granted: Boolean) -> Unit = {}
): PermissionRequester {
    val context = LocalContext.current
    val latestOnResult by rememberUpdatedState(onResult)
    val requester = remember(context, permissions) { PermissionRequester(context, permissions, anyOf) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        requester.onResult()
        latestOnResult(requester.isGranted)
    }
    requester.launch = launcher::launch
    LifecycleResumeEffect(requester) {
        requester.refresh()
        onPauseOrDispose { }
    }
    return requester
}
