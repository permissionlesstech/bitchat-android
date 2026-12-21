package com.bitchat.android.onboarding

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.bitchat.android.diagnostics.DebugPreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction over device/permission state used by [AppStartupGate] and [OnboardingViewModel]
 * so readiness transitions are 100% deterministic in unit tests.
 */
interface ReadinessSource {
    fun snapshot(bluetoothSkipped: Boolean): Readiness
    fun isFirstTimeLaunch(): Boolean
    fun checkBluetoothStatus(): BluetoothStatus
    fun checkLocationStatus(): LocationStatus
    fun checkBatteryOptimizationStatus(): BatteryOptimizationStatus
    fun isBleRequired(): Boolean
    fun areRequiredPermissionsGranted(): Boolean
    fun getMissingRequiredPermissions(): List<String>
    fun getUnrequestedOptionalPermissions(): List<String>
    fun getBackgroundLocationPermission(): String?
    fun markOptionalPermissionsRequested(permissions: Collection<String>)
    fun markOnboardingComplete()
    fun markWelcomeSeen()
    fun skipBatteryOptimization()
    fun skipBackgroundLocation()
    fun observeSystemEvents(): Flow<SystemEvent>
}

/**
 * Process-wide reader of Android Bluetooth, Location, Battery Optimization, and runtime
 * permission readiness. Keeps all preference files and keys byte-identical to prior releases.
 */
@Singleton
class DeviceReadiness @Inject constructor(
    @ApplicationContext private val context: Context
) : ReadinessSource {

    companion object {
        private const val TAG = "DeviceReadiness"
    }

    private val permissionManager by lazy { PermissionManager(context) }

    override fun snapshot(bluetoothSkipped: Boolean): Readiness {
        return Readiness(
            isFirstTimeLaunch = permissionManager.isFirstTimeLaunch(),
            bleRequired = isBleRequired(),
            bluetooth = checkBluetoothStatus(),
            bluetoothSkipped = bluetoothSkipped,
            location = checkLocationStatus(),
            batteryOptimization = checkBatteryOptimizationStatus(),
            batteryOptimizationSkipped = BatteryOptimizationPreferenceManager.isSkipped(context),
            requiredPermissionsGranted = permissionManager.areRequiredPermissionsGranted(),
            hasUnrequestedOptionalPermissions = permissionManager.getUnrequestedOptionalPermissions().isNotEmpty(),
            needsBackgroundLocation = permissionManager.needsBackgroundLocationPermission(),
            backgroundLocationGranted = permissionManager.isBackgroundLocationGranted(),
            backgroundLocationSkipped = BackgroundLocationPreferenceManager.isSkipped(context),
            permissionCategories = permissionManager.getCategorizedPermissions(),
            welcomeSeen = permissionManager.isWelcomeSeen()
        )
    }

    override fun isFirstTimeLaunch(): Boolean = permissionManager.isFirstTimeLaunch()

    override fun isBleRequired(): Boolean = try {
        DebugPreferenceManager.getBleEnabled(true)
    } catch (_: Exception) {
        true
    }

    override fun checkBluetoothStatus(): BluetoothStatus {
        val adapter = try {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query Bluetooth adapter: ${e.message}")
            null
        } ?: return BluetoothStatus.NOT_SUPPORTED

        return try {
            if (adapter.isEnabled) BluetoothStatus.ENABLED else BluetoothStatus.DISABLED
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException querying Bluetooth state: ${e.message}")
            BluetoothStatus.DISABLED
        } catch (e: Exception) {
            Log.w(TAG, "Exception querying Bluetooth state: ${e.message}")
            BluetoothStatus.DISABLED
        }
    }

    override fun checkLocationStatus(): LocationStatus {
        val locationManager = try {
            context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query LocationManager: ${e.message}")
            null
        } ?: return LocationStatus.NOT_AVAILABLE

        val enabled = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                locationManager.isLocationEnabled
            } else {
                @Suppress("DEPRECATION")
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Exception checking location status: ${e.message}")
            false
        }
        return if (enabled) LocationStatus.ENABLED else LocationStatus.DISABLED
    }

    override fun checkBatteryOptimizationStatus(): BatteryOptimizationStatus {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return BatteryOptimizationStatus.NOT_SUPPORTED
        }
        val powerManager = try {
            context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        } catch (_: Exception) {
            null
        } ?: return BatteryOptimizationStatus.NOT_SUPPORTED

        return try {
            if (powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
                BatteryOptimizationStatus.DISABLED
            } else {
                BatteryOptimizationStatus.ENABLED
            }
        } catch (e: Exception) {
            Log.w(TAG, "Exception checking battery optimization: ${e.message}")
            BatteryOptimizationStatus.NOT_SUPPORTED
        }
    }

    override fun areRequiredPermissionsGranted(): Boolean =
        permissionManager.areRequiredPermissionsGranted()

    override fun getMissingRequiredPermissions(): List<String> =
        permissionManager.getMissingPermissions()

    override fun getUnrequestedOptionalPermissions(): List<String> =
        permissionManager.getUnrequestedOptionalPermissions()

    override fun getBackgroundLocationPermission(): String? =
        permissionManager.getBackgroundLocationPermission()

    override fun markOptionalPermissionsRequested(permissions: Collection<String>) {
        permissionManager.markOptionalPermissionsRequested(permissions)
    }

    override fun markOnboardingComplete() {
        permissionManager.markOnboardingComplete()
    }

    override fun markWelcomeSeen() {
        permissionManager.markWelcomeSeen()
    }

    override fun skipBatteryOptimization() {
        BatteryOptimizationPreferenceManager.setSkipped(context, true)
    }

    override fun skipBackgroundLocation() {
        BackgroundLocationPreferenceManager.setSkipped(context, true)
    }

    override fun observeSystemEvents(): Flow<SystemEvent> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        val state = intent.getIntExtra(
                            BluetoothAdapter.EXTRA_STATE,
                            BluetoothAdapter.ERROR
                        )
                        when (state) {
                            BluetoothAdapter.STATE_ON ->
                                trySend(SystemEvent.BluetoothChanged(BluetoothStatus.ENABLED))
                            BluetoothAdapter.STATE_OFF ->
                                trySend(SystemEvent.BluetoothChanged(BluetoothStatus.DISABLED))
                        }
                    }
                    LocationManager.PROVIDERS_CHANGED_ACTION -> {
                        trySend(SystemEvent.LocationChanged(checkLocationStatus()))
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        awaitClose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
}
