package com.bitchat.android.onboarding

import org.junit.Assert.assertEquals
import org.junit.Test

class NextStepTest {

    private fun readyBase() = Readiness(
        isFirstTimeLaunch = false,
        bleRequired = true,
        bluetooth = BluetoothStatus.ENABLED,
        bluetoothSkipped = false,
        location = LocationStatus.ENABLED,
        batteryOptimization = BatteryOptimizationStatus.DISABLED,
        batteryOptimizationSkipped = false,
        requiredPermissionsGranted = true,
        hasUnrequestedOptionalPermissions = false,
        needsBackgroundLocation = true,
        backgroundLocationGranted = true,
        backgroundLocationSkipped = false
    )

    @Test
    fun `first-time launch with missing permissions explains them even when radios are off`() {
        val readiness = readyBase().copy(
            isFirstTimeLaunch = true,
            requiredPermissionsGranted = false,
            bluetooth = BluetoothStatus.DISABLED,
            location = LocationStatus.DISABLED,
            batteryOptimization = BatteryOptimizationStatus.ENABLED
        )
        assertEquals(OnboardingStep.PermissionExplanation(emptyList()), nextStep(readiness))
    }

    @Test
    fun `only a fresh install that has not seen the welcome gets it`() {
        val fresh = readyBase().copy(
            isFirstTimeLaunch = true,
            welcomeSeen = false,
            requiredPermissionsGranted = false,
            bluetooth = BluetoothStatus.DISABLED
        )
        assertEquals(OnboardingStep.Welcome, nextStep(fresh))
        assertEquals(OnboardingStep.PermissionExplanation(emptyList()), nextStep(fresh.copy(welcomeSeen = true)))
        // Someone who updates the app finished onboarding before the welcome existed.
        assertEquals(OnboardingStep.Ready, nextStep(readyBase().copy(welcomeSeen = false)))
    }

    @Test
    fun `first-time launch skips permission explanation when nothing is left to request`() {
        val granted = readyBase().copy(isFirstTimeLaunch = true)
        assertEquals(OnboardingStep.Ready, nextStep(granted))
        assertEquals(
            OnboardingStep.BluetoothCheck(BluetoothStatus.DISABLED),
            nextStep(granted.copy(bluetooth = BluetoothStatus.DISABLED))
        )
        assertEquals(
            OnboardingStep.PermissionExplanation(emptyList()),
            nextStep(granted.copy(hasUnrequestedOptionalPermissions = true))
        )
    }

    @Test
    fun `returning user checks bluetooth before location, battery, and permissions`() {
        val readiness = readyBase().copy(
            bluetooth = BluetoothStatus.DISABLED,
            location = LocationStatus.DISABLED
        )
        assertEquals(OnboardingStep.BluetoothCheck(BluetoothStatus.DISABLED), nextStep(readiness))
    }

    @Test
    fun `bluetooth skip or bleRequired=false bypasses bluetooth check`() {
        val skipped = readyBase().copy(bluetooth = BluetoothStatus.DISABLED, bluetoothSkipped = true)
        assertEquals(OnboardingStep.Ready, nextStep(skipped))

        val bleOff = readyBase().copy(bluetooth = BluetoothStatus.DISABLED, bleRequired = false)
        assertEquals(OnboardingStep.Ready, nextStep(bleOff))
    }

    @Test
    fun `battery optimization skip is respected even after re-checking`() {
        val enabledNotSkipped = readyBase().copy(
            batteryOptimization = BatteryOptimizationStatus.ENABLED,
            batteryOptimizationSkipped = false
        )
        assertEquals(
            OnboardingStep.BatteryOptimizationCheck(BatteryOptimizationStatus.ENABLED),
            nextStep(enabledNotSkipped)
        )

        val enabledSkipped = enabledNotSkipped.copy(batteryOptimizationSkipped = true)
        assertEquals(OnboardingStep.Ready, nextStep(enabledSkipped))
    }

    @Test
    fun `unrequested optional permission prompts explanation once while missing required prompts too`() {
        assertEquals(
            OnboardingStep.PermissionExplanation(emptyList()),
            nextStep(readyBase().copy(hasUnrequestedOptionalPermissions = true))
        )
        assertEquals(
            OnboardingStep.PermissionExplanation(emptyList()),
            nextStep(readyBase().copy(requiredPermissionsGranted = false))
        )
    }

    @Test
    fun `background location is requested unless granted or skipped`() {
        val needed = readyBase().copy(
            needsBackgroundLocation = true,
            backgroundLocationGranted = false,
            backgroundLocationSkipped = false
        )
        assertEquals(OnboardingStep.BackgroundLocationExplanation, nextStep(needed))
        assertEquals(OnboardingStep.Ready, nextStep(needed.copy(backgroundLocationSkipped = true)))
        assertEquals(OnboardingStep.Ready, nextStep(needed.copy(needsBackgroundLocation = false)))
    }
}
