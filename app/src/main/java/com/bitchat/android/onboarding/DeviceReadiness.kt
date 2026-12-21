package com.bitchat.android.onboarding

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.bitchat.android.diagnostics.DebugPreferenceManager
import com.bitchat.android.service.MeshForegroundService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Device and permission state behind the in-context prompts, abstracted for unit tests. */
interface ReadinessSource {
    fun nearbyStatus(): NearbyStatus

    /** False once notifications can be posted, and before Android 13, where they need no permission. */
    fun needsNotificationPermission(): Boolean

    /** True while nothing can be notified about, whether refused here or switched off in settings. */
    fun areNotificationsOff(): Boolean

    /** True while battery optimization may cut the mesh off in the background. */
    fun isBatteryOptimized(): Boolean

    /** False while nothing can arrive, and so nothing can notify, once the app is closed. */
    fun canRunInBackground(): Boolean

    /** Emits whenever Bluetooth or device location is switched on or off. */
    fun radioChanges(): Flow<Unit>
}

@Singleton
class DeviceReadiness @Inject constructor(
    @ApplicationContext private val context: Context
) : ReadinessSource {

    override fun nearbyStatus(): NearbyStatus {
        val adapter = runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter
        }.getOrNull()
        return nearbyStatus(
            // No adapter leaves nothing to turn on.
            bleEnabled = adapter != null &&
                runCatching { DebugPreferenceManager.getBleEnabled(true) }.getOrDefault(true),
            permissionsGranted = NearbyPermissions.bluetoothGranted(context),
            bluetoothOn = runCatching { adapter?.isEnabled == true }.getOrDefault(false),
            scanNeedsLocation = NearbyPermissions.scanNeedsLocation,
            locationOn = runCatching {
                context.getSystemService(LocationManager::class.java)
                    ?.let(LocationManagerCompat::isLocationEnabled) == true
            }.getOrDefault(false)
        )
    }

    override fun needsNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !context.isGranted(Manifest.permission.POST_NOTIFICATIONS)

    override fun areNotificationsOff(): Boolean =
        !NotificationManagerCompat.from(context).areNotificationsEnabled()

    override fun isBatteryOptimized(): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) == false
    }.getOrDefault(false)

    override fun canRunInBackground(): Boolean = MeshForegroundService.canRunInBackground(context)

    override fun radioChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }
}
