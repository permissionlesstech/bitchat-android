package com.bitchat.android.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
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
import com.bitchat.android.R
import com.bitchat.android.ui.placefeed.findActivity
import com.bitchat.android.ui.placefeed.openAppDetailsSettings
import com.bitchat.android.ui.placefeed.startSettings

internal val MicrophonePermission = listOf(Manifest.permission.RECORD_AUDIO)
internal val CameraPermission = listOf(Manifest.permission.CAMERA)

@SuppressLint("InlinedApi")
internal val NotificationPermission = listOf(Manifest.permission.POST_NOTIFICATIONS)

/** Android lets the user grant either; ask with `anyOf`, as most features work with both. */
internal val LocationPermission = listOf(
    Manifest.permission.ACCESS_COARSE_LOCATION,
    Manifest.permission.ACCESS_FINE_LOCATION
)

/** Upgrades approximate access to precise. Android requires asking for the two together. */
internal val PreciseLocationPermission = LocationPermission.reversed()

/**
 * Asks for [permissions] from the feature that needs them, so that asking always leads somewhere:
 * to Android's dialog or, once Android no longer shows it, to the settings that can still grant it.
 *
 * Android does not say whether it would show the dialog, and the answer changes outside the app
 * (in settings, or when it takes a permission back from an unused app). So [request] always tries
 * the dialog first, and [isBlocked] is only what was true the last time.
 */
@Stable
internal class PermissionRequester(
    private val context: Context,
    val permissions: List<String>,
    /** One of [required] is enough. */
    private val anyOf: Boolean = false,
    /**
     * What the feature cannot do without. The rest of [permissions] is asked for along with it,
     * but neither its grant nor its refusal decides the outcome.
     */
    private val required: List<String> = permissions,
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private val prefs = context.getSharedPreferences("bitchat_permissions", Context.MODE_PRIVATE)
    // Per request, so that two features asking for overlapping permissions keep apart.
    private val blockedKey = "blocked_" + required.sorted().joinToString(",") + if (anyOf) "|any" else ""

    /** Before Android 13, notifications can only be switched off, and back on, in settings. */
    private val onlyInSettings = permissions == NotificationPermission &&
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU

    internal var launch: (Array<String>) -> Unit = {}

    var isGranted by mutableStateOf(false)
        private set

    /** Android has stopped showing its dialog, as far as we know: [request] leads to settings. */
    var isBlocked by mutableStateOf(false)
        private set

    /** The user has said no, so a word on what the permission is for is in order. */
    var wasDenied by mutableStateOf(false)
        private set

    private var askedAtMs: Long? = null
    private var hadBeenDenied = false
    private var wasDismissed = false

    init {
        refresh()
    }

    fun request() {
        refresh()
        if (onlyInSettings) return openPermissionSettings(context, permissions)
        // A second request while the first is up is refused by Android, which is not an answer.
        if (askedAtMs != null) return
        askedAtMs = now()
        hadBeenDenied = canExplain()
        launch(permissions.toTypedArray())
    }

    internal fun refresh() {
        isGranted = if (anyOf) required.any(context::isGranted) else required.all(context::isGranted)
        // Once granted, or while Android would still show its dialog, an earlier block is over.
        rememberBlocked(
            !isGranted && !canExplain() && (onlyInSettings || prefs.getBoolean(blockedKey, false))
        )
    }

    /** The app is in front again, so no dialog is up, whether or not its result arrived. */
    internal fun onResume() {
        askedAtMs = null
        refresh()
    }

    /**
     * Returns whether the user has answered. If not, no dialog came up and settings are open.
     * [answered] is false when Android dropped the request.
     */
    internal fun onResult(answered: Boolean = true): Boolean {
        val tookMs = askedAtMs?.let { now() - it }
        askedAtMs = null
        refresh()
        if (isGranted || canExplain() || !answered) return true
        if (hadBeenDenied) {
            // The second "no", and to Android the final one.
            rememberBlocked(true)
            return true
        }
        // Either Android showed nothing, or the dialog was closed without an answer. Only the
        // time tells them apart; on a device too slow for that, the second time counts as shown
        // nothing, so that tapping never keeps doing nothing.
        val showedNothing = (tookMs != null && tookMs < NO_DIALOG_WITHIN_MS) || isBlocked || wasDismissed
        wasDismissed = !showedNothing
        if (!showedNothing) return true
        rememberBlocked(true)
        openPermissionSettings(context, required)
        return false
    }

    /** True after a first "no", when Android shows its dialog once more. */
    private fun canExplain(): Boolean = context.findActivity()?.let { activity ->
        required.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    } ?: false

    private fun rememberBlocked(blocked: Boolean) {
        isBlocked = blocked
        wasDenied = !isGranted && (blocked || canExplain())
        if (prefs.getBoolean(blockedKey, false) != blocked) prefs.edit { putBoolean(blockedKey, blocked) }
    }

    internal companion object {
        /** Nobody reads and closes a dialog this fast; Android's silent refusal takes less. */
        const val NO_DIALOG_WITHIN_MS = 700L
    }
}

/**
 * [onResult] is called once the user has answered. When settings had to be opened instead, nothing
 * is reported: the requester's state follows what the user changed there.
 */
@Composable
internal fun rememberPermissionRequester(
    permissions: List<String>,
    anyOf: Boolean = false,
    required: List<String> = permissions,
    onResult: (granted: Boolean) -> Unit = {}
): PermissionRequester {
    val context = LocalContext.current
    val latestOnResult by rememberUpdatedState(onResult)
    val requester = remember(context, permissions, anyOf, required) {
        PermissionRequester(context, permissions, anyOf, required)
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { answers ->
        if (requester.onResult(answered = answers.isNotEmpty())) latestOnResult(requester.isGranted)
    }
    requester.launch = launcher::launch
    LifecycleResumeEffect(requester) {
        requester.onResume()
        onPauseOrDispose { }
    }
    return requester
}

/**
 * Opens the closest settings screen to [permissions] that Android lets apps open. That is the
 * app's own page for all but notifications, so a toast says where to go from there.
 */
internal fun openPermissionSettings(context: Context, permissions: List<String>) {
    if (permissions == NotificationPermission) {
        startSettings(
            context,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        )
        return
    }
    openAppDetailsSettings(context)
    permissionGroupLabel(context, permissions)?.let { label ->
        Toast.makeText(
            context,
            context.getString(R.string.permission_settings_hint, label),
            Toast.LENGTH_LONG
        ).show()
    }
}

/** What Android's settings call the group, in the device's language. */
@SuppressLint("InlinedApi")
private fun permissionGroupLabel(context: Context, permissions: List<String>): String? {
    val group = when (permissions.firstOrNull { !context.isGranted(it) } ?: permissions.firstOrNull()) {
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.ACCESS_FINE_LOCATION -> Manifest.permission_group.LOCATION
        Manifest.permission.RECORD_AUDIO -> Manifest.permission_group.MICROPHONE
        Manifest.permission.CAMERA -> Manifest.permission_group.CAMERA
        else -> Manifest.permission_group.NEARBY_DEVICES
    }
    return runCatching {
        val packages = context.packageManager
        packages.getPermissionGroupInfo(group, 0).loadLabel(packages).toString()
    }.getOrNull()
}
