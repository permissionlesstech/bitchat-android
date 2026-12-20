package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Power
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.ui.theme.LocalBitchatPalette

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
        BatteryOptimizationStatus.ENABLED -> {
            BatteryOptimizationEnabledContent(
                modifier = modifier,
                onDisableBatteryOptimization = onDisableBatteryOptimization,
                onRetry = onRetry,
                onSkip = onSkip,
                isLoading = isLoading
            )
        }

        BatteryOptimizationStatus.DISABLED -> {
            BatteryOptimizationCheckingContent(modifier = modifier)
        }

        BatteryOptimizationStatus.NOT_SUPPORTED -> {
            BatteryOptimizationNotSupportedContent(
                modifier = modifier,
                onRetry = onRetry
            )
        }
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

    OnboardingScaffold(
        modifier = modifier,
        actions = {
            OnboardingPrimaryButton(
                text = stringResource(R.string.disable_battery_optimization),
                onClick = onDisableBatteryOptimization,
                loading = isLoading,
            )
            OnboardingSecondaryActions {
                OnboardingTextAction(
                    text = stringResource(R.string.check_again),
                    onClick = onRetry,
                    enabled = !isLoading,
                )
                OnboardingTextAction(
                    text = stringResource(R.string.battery_optimization_skip),
                    onClick = {
                        BatteryOptimizationPreferenceManager.setSkipped(context, true)
                        onSkip()
                    },
                    enabled = !isLoading,
                )
            }
        },
    ) {
        OnboardingPageHeader(
            eyebrow = stringResource(R.string.battery_optimization_detected_title),
            title = stringResource(R.string.battery_optimization_enabled_title),
            heroIcon = Icons.Outlined.Power,
            heroContentDescription = stringResource(R.string.cd_battery_optimization),
            body = stringResource(R.string.battery_optimization_explanation_short),
        )

        OnboardingSectionLabel(
            text = stringResource(R.string.benefits_of_disabling),
            icon = Icons.Outlined.CheckCircle,
            iconContentDescription = stringResource(R.string.cd_benefits),
        )
        OnboardingPointsCard(
            points = bulletPoints(
                text = stringResource(R.string.battery_benefits_short),
                icons = listOf(Icons.Outlined.DoneAll, Icons.Outlined.Hub, Icons.Outlined.Link),
                fallback = Icons.Outlined.CheckCircle,
            ),
        )
    }
}

@Composable
private fun BatteryOptimizationCheckingContent(modifier: Modifier) {
    val palette = LocalBitchatPalette.current
    OnboardingCenteredFrame(modifier = modifier) {
        OnboardingStatus(
            title = stringResource(R.string.battery_optimization_disabled_title),
            body = stringResource(R.string.battery_optimization_success_message),
            hero = {
                OnboardingHeroIcon(
                    icon = Icons.Outlined.BatteryStd,
                    contentDescription = stringResource(R.string.cd_checking_battery_optimization),
                    tint = palette.accentGreen,
                )
            },
            extra = {
                // The coordinator moves on by itself; a small spinner says so.
                Spacer(Modifier.height(4.dp))
                OnboardingSpinner(size = 22.dp)
            },
        )
    }
}

@Composable
private fun BatteryOptimizationNotSupportedContent(
    modifier: Modifier,
    onRetry: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    OnboardingCenteredFrame(
        modifier = modifier,
        actions = {
            OnboardingPrimaryButton(
                text = stringResource(R.string.continue_btn),
                onClick = onRetry,
            )
        },
    ) {
        OnboardingStatus(
            title = stringResource(R.string.battery_optimization_not_required),
            body = stringResource(R.string.battery_optimization_not_supported_message),
            hero = {
                OnboardingHeroIcon(
                    icon = Icons.Outlined.CheckCircle,
                    contentDescription = stringResource(R.string.cd_not_supported_battery_optimization),
                    tint = palette.accentGreen,
                )
            },
        )
    }
}
