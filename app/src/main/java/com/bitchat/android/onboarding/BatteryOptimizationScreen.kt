package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTextButton

/**
 * Screen shown when checking battery optimization status or requesting battery optimization disable
 */
@Composable
fun BatteryOptimizationScreen(
    modifier: Modifier,
    status: BatteryOptimizationStatus,
    onDisableBatteryOptimization: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit,
    isLoading: Boolean = false
) {
    val context = LocalContext.current

    // Initialize preference manager
    LaunchedEffect(Unit) {
        BatteryOptimizationPreferenceManager.init(context)
    }

    when (status) {
        BatteryOptimizationStatus.ENABLED -> BatteryOptimizationEnabledContent(
            modifier = modifier,
            onDisableBatteryOptimization = onDisableBatteryOptimization,
            onRetry = onRetry,
            onSkip = onSkip,
            isLoading = isLoading
        )
        BatteryOptimizationStatus.DISABLED -> BatteryOptimizationCheckingContent(modifier = modifier)
        BatteryOptimizationStatus.NOT_SUPPORTED -> BatteryOptimizationNotSupportedContent(
            modifier = modifier,
            onRetry = onRetry
        )
    }
}

@Composable
private fun BatteryOptimizationEnabledContent(
    modifier: Modifier,
    onDisableBatteryOptimization: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit,
    isLoading: Boolean
) {
    val context = LocalContext.current

    OnboardingLayout(
        modifier = modifier,
        centerContent = true,
        actions = {
            if (isLoading) {
                OnboardingBusyIndicator()
            } else {
                BitchatPrimaryButton(
                    text = stringResource(R.string.disable_battery_optimization),
                    onClick = onDisableBatteryOptimization,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BitchatTextButton(
                    text = stringResource(R.string.check_again),
                    onClick = onRetry,
                    modifier = Modifier.weight(1f),
                    enabled = !isLoading,
                )
                BitchatTextButton(
                    text = stringResource(R.string.battery_optimization_skip),
                    onClick = {
                        BatteryOptimizationPreferenceManager.setSkipped(context, true)
                        onSkip()
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !isLoading,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        OnboardingIllustration(
            icon = Icons.Rounded.BatteryAlert,
            contentDescription = stringResource(R.string.cd_battery_optimization),
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.battery_optimization_enabled_title),
            body = stringResource(R.string.battery_optimization_explanation_short),
        )
        Spacer(Modifier.height(28.dp))
        OnboardingChecklist(
            title = stringResource(R.string.benefits_of_disabling),
            bullets = stringResource(R.string.battery_benefits_short),
        )
    }
}

@Composable
private fun BatteryOptimizationCheckingContent(modifier: Modifier) {
    OnboardingLayout(modifier = modifier, centerContent = true) {
        OnboardingIllustration(
            icon = Icons.Rounded.BatteryChargingFull,
            contentDescription = stringResource(R.string.cd_checking_battery_optimization),
            showProgress = true,
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.battery_optimization_disabled_title),
            body = stringResource(R.string.battery_optimization_success_message),
        )
    }
}

@Composable
private fun BatteryOptimizationNotSupportedContent(
    modifier: Modifier,
    onRetry: () -> Unit
) {
    OnboardingLayout(
        modifier = modifier,
        centerContent = true,
        actions = {
            BitchatPrimaryButton(
                text = stringResource(R.string.continue_btn),
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        OnboardingIllustration(
            icon = Icons.Rounded.CheckCircle,
            contentDescription = stringResource(R.string.cd_not_supported_battery_optimization),
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.battery_optimization_not_required),
            body = stringResource(R.string.battery_optimization_not_supported_message),
        )
    }
}
