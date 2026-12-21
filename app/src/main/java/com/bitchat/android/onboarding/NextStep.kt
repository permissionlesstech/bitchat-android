package com.bitchat.android.onboarding

/**
 * Ordered steps determined purely from a [Readiness] snapshot.
 */
sealed interface OnboardingStep {
    data object Welcome : OnboardingStep
    data class BluetoothCheck(val status: BluetoothStatus) : OnboardingStep
    data class LocationCheck(val status: LocationStatus) : OnboardingStep
    data class BatteryOptimizationCheck(val status: BatteryOptimizationStatus) : OnboardingStep
    data class PermissionExplanation(val categories: List<PermissionCategory>) : OnboardingStep
    data object BackgroundLocationExplanation : OnboardingStep
    data object Ready : OnboardingStep
}

/**
 * Pure decision function mapping a [Readiness] snapshot to the next required onboarding step.
 *
 * - A fresh install starts with the welcome, once.
 * - First-time users with missing permissions explain & request them before being asked to toggle Bluetooth,
 *   Location, or Battery Optimization. The explanation is skipped when nothing is left to request.
 * - Returning users check Bluetooth (unless BLE is disabled or skipped for this session),
 *   Location services, Battery Optimization (unless previously skipped), runtime/optional
 *   permissions, and optional background location (unless granted or previously skipped).
 */
fun nextStep(readiness: Readiness): OnboardingStep {
    if (readiness.isFirstTimeLaunch && !readiness.welcomeSeen) {
        return OnboardingStep.Welcome
    }

    val hasPermissionsToRequest =
        !readiness.requiredPermissionsGranted || readiness.hasUnrequestedOptionalPermissions

    if (readiness.isFirstTimeLaunch && hasPermissionsToRequest) {
        return OnboardingStep.PermissionExplanation(readiness.permissionCategories)
    }

    if (readiness.bleRequired && !readiness.bluetoothSkipped && readiness.bluetooth != BluetoothStatus.ENABLED) {
        return OnboardingStep.BluetoothCheck(readiness.bluetooth)
    }

    if (readiness.location != LocationStatus.ENABLED) {
        return OnboardingStep.LocationCheck(readiness.location)
    }

    if (!readiness.batteryOptimizationSkipped && readiness.batteryOptimization == BatteryOptimizationStatus.ENABLED) {
        return OnboardingStep.BatteryOptimizationCheck(readiness.batteryOptimization)
    }

    if (hasPermissionsToRequest) {
        return OnboardingStep.PermissionExplanation(readiness.permissionCategories)
    }

    if (readiness.needsBackgroundLocation &&
        !readiness.backgroundLocationGranted &&
        !readiness.backgroundLocationSkipped
    ) {
        return OnboardingStep.BackgroundLocationExplanation
    }

    return OnboardingStep.Ready
}
