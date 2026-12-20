package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTextButton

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
        BluetoothStatus.DISABLED -> BluetoothDisabledContent(
            modifier = modifier,
            onEnableBluetooth = onEnableBluetooth,
            onSkip = onSkip,
            isLoading = isLoading
        )
        BluetoothStatus.NOT_SUPPORTED -> BluetoothNotSupportedContent(
            modifier = modifier,
            onSkip = onSkip
        )
        BluetoothStatus.ENABLED -> BluetoothCheckingContent(modifier = modifier)
    }
}

@Composable
private fun BluetoothDisabledContent(
    modifier: Modifier,
    onEnableBluetooth: () -> Unit,
    onSkip: () -> Unit,
    isLoading: Boolean
) {
    OnboardingLayout(
        modifier = modifier,
        centerContent = true,
        actions = {
            if (isLoading) {
                OnboardingBusyIndicator()
            } else {
                BitchatPrimaryButton(
                    text = stringResource(R.string.enable_bluetooth),
                    onClick = onEnableBluetooth,
                    modifier = Modifier.fillMaxWidth(),
                )
                BitchatTextButton(
                    text = stringResource(R.string.skip),
                    onClick = onSkip,
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        OnboardingIllustration(
            icon = Icons.Rounded.Bluetooth,
            contentDescription = stringResource(R.string.cd_bluetooth),
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(title = stringResource(R.string.bluetooth_recommended))
        Spacer(Modifier.height(28.dp))
        OnboardingChecklist(
            title = stringResource(R.string.bluetooth_needs_for),
            bullets = stringResource(R.string.bluetooth_needs_bullets),
        )
    }
}

@Composable
private fun BluetoothNotSupportedContent(
    modifier: Modifier,
    onSkip: () -> Unit
) {
    OnboardingLayout(
        modifier = modifier,
        centerContent = true,
        actions = {
            BitchatPrimaryButton(
                text = stringResource(R.string.continue_btn),
                onClick = onSkip,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        OnboardingIllustration(
            icon = Icons.Rounded.BluetoothDisabled,
            contentDescription = stringResource(R.string.cd_error),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.bluetooth_not_supported),
            body = stringResource(R.string.bluetooth_unsupported_explanation),
        )
    }
}

@Composable
private fun BluetoothCheckingContent(modifier: Modifier) {
    OnboardingLayout(modifier = modifier, centerContent = true) {
        OnboardingIllustration(
            icon = Icons.Rounded.Bluetooth,
            contentDescription = null,
            showProgress = true,
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.checking_bluetooth_status),
            titleStyle = MaterialTheme.typography.titleLarge,
        )
    }
}
