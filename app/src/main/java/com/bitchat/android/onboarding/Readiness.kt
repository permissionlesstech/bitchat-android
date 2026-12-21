package com.bitchat.android.onboarding

enum class BluetoothStatus {
    ENABLED,
    DISABLED,
    NOT_SUPPORTED
}

enum class LocationStatus {
    ENABLED,
    DISABLED,
    NOT_AVAILABLE
}

enum class BatteryOptimizationStatus {
    ENABLED,
    DISABLED,
    NOT_SUPPORTED
}

/**
 * Immutable snapshot of device readiness inputs used by [nextStep] to decide what onboarding
 * screen (if any) must be shown before entering the main chat.
 */
data class Readiness(
    val isFirstTimeLaunch: Boolean,
    val bleRequired: Boolean,
    val bluetooth: BluetoothStatus,
    val bluetoothSkipped: Boolean,
    val location: LocationStatus,
    val batteryOptimization: BatteryOptimizationStatus,
    val batteryOptimizationSkipped: Boolean,
    val requiredPermissionsGranted: Boolean,
    val hasUnrequestedOptionalPermissions: Boolean,
    val needsBackgroundLocation: Boolean,
    val backgroundLocationGranted: Boolean,
    val backgroundLocationSkipped: Boolean,
    val permissionCategories: List<PermissionCategory> = emptyList(),
    val welcomeSeen: Boolean = true
)
