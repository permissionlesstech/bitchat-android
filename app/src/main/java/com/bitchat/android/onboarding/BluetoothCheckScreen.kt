package com.bitchat.android.onboarding

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R

/**
 * Asks the user to turn Bluetooth on, or explains that the device has none.
 */
@Composable
fun BluetoothCheckScreen(
    modifier: Modifier,
    status: BluetoothStatus,
    onEnableBluetooth: () -> Unit,
    onSkip: () -> Unit,
    isLoading: Boolean = false
) {
    when (status) {
        BluetoothStatus.DISABLED -> OnboardingPrompt(
            modifier = modifier,
            icon = Icons.Outlined.Bluetooth,
            title = stringResource(R.string.bluetooth_recommended),
            body = stringResource(R.string.perm_nearby_devices_desc),
            primary = OnboardingButton(stringResource(R.string.enable_bluetooth), onEnableBluetooth),
            secondary = OnboardingButton(stringResource(R.string.skip), onSkip),
            isLoading = isLoading
        )
        BluetoothStatus.NOT_SUPPORTED -> OnboardingPrompt(
            modifier = modifier,
            icon = Icons.Outlined.BluetoothDisabled,
            title = stringResource(R.string.bluetooth_not_supported),
            primary = OnboardingButton(stringResource(R.string.continue_btn), onSkip)
        )
        BluetoothStatus.ENABLED -> InitializingScreen(modifier)
    }
}
