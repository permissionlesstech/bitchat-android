package com.bitchat.android.onboarding

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Screen shown when checking Bluetooth status or requesting Bluetooth enable
 */
@Composable
fun BluetoothCheckScreen(
    modifier: Modifier,
    status: BluetoothStatus,
    onEnableBluetooth: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit,
    isLoading: Boolean = false
) {
    when (status) {
        BluetoothStatus.DISABLED -> {
            BluetoothDisabledContent(
                modifier = modifier,
                onEnableBluetooth = onEnableBluetooth,
                onSkip = onSkip,
                isLoading = isLoading
            )
        }
        BluetoothStatus.NOT_SUPPORTED -> {
            BluetoothNotSupportedContent(
                modifier = modifier,
                onSkip = onSkip
            )
        }
        BluetoothStatus.ENABLED -> {
            BluetoothCheckingContent(modifier = modifier)
        }
    }
}

@Composable
private fun BluetoothDisabledContent(
    modifier: Modifier,
    onEnableBluetooth: () -> Unit,
    onSkip: () -> Unit,
    isLoading: Boolean
) {
    OnboardingScaffold(
        modifier = modifier,
        actions = {
            OnboardingPrimaryButton(
                text = stringResource(R.string.enable_bluetooth),
                onClick = onEnableBluetooth,
                loading = isLoading,
            )
            // Skipping is hidden while the system enable request is in flight.
            if (!isLoading) {
                OnboardingSecondaryActions {
                    OnboardingTextAction(
                        text = stringResource(R.string.skip),
                        onClick = onSkip,
                    )
                }
            }
        },
    ) {
        OnboardingPageHeader(
            title = stringResource(R.string.bluetooth_recommended),
            heroIcon = Icons.Outlined.Bluetooth,
            heroContentDescription = stringResource(R.string.cd_bluetooth),
            body = stringResource(R.string.bluetooth_needs_for),
        )
        OnboardingPointsCard(
            points = bulletPoints(
                text = stringResource(R.string.bluetooth_needs_bullets),
                icons = listOf(
                    Icons.Outlined.PersonSearch,
                    Icons.Outlined.Hub,
                    Icons.Outlined.Forum,
                    Icons.Outlined.CloudOff,
                ),
                fallback = Icons.Outlined.Bluetooth,
            ),
        )
    }
}

@Composable
private fun BluetoothNotSupportedContent(
    modifier: Modifier,
    onSkip: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    OnboardingCenteredFrame(
        modifier = modifier,
        actions = {
            OnboardingPrimaryButton(
                text = stringResource(R.string.continue_btn),
                onClick = onSkip,
            )
        },
    ) {
        OnboardingStatus(
            title = stringResource(R.string.bluetooth_not_supported),
            body = stringResource(R.string.bluetooth_unsupported_explanation),
            hero = {
                OnboardingHeroIcon(
                    icon = Icons.Outlined.BluetoothDisabled,
                    contentDescription = null,
                    tint = palette.accentRed,
                    lifted = false,
                )
            },
        )
    }
}

@Composable
private fun BluetoothCheckingContent(modifier: Modifier) {
    OnboardingCenteredFrame(modifier = modifier) {
        OnboardingStatus(
            title = stringResource(R.string.checking_bluetooth_status),
            body = null,
            hero = { OnboardingLoadingMark() },
        )
    }
}
