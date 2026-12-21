package com.bitchat.android.onboarding

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Power
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R

/**
 * Asks the user to exempt bitchat from battery optimization so it can run in the background.
 */
@Composable
fun BatteryOptimizationScreen(
    modifier: Modifier,
    status: BatteryOptimizationStatus,
    onDisableBatteryOptimization: () -> Unit,
    onSkip: () -> Unit,
    isLoading: Boolean = false
) {
    when (status) {
        BatteryOptimizationStatus.ENABLED -> OnboardingPrompt(
            modifier = modifier,
            icon = Icons.Outlined.Power,
            title = stringResource(R.string.perm_type_background_activity),
            body = stringResource(R.string.perm_background_activity_desc),
            primary = OnboardingButton(
                stringResource(R.string.continue_btn),
                onDisableBatteryOptimization
            ),
            secondary = OnboardingButton(stringResource(R.string.skip), onSkip),
            isLoading = isLoading
        )
        BatteryOptimizationStatus.DISABLED,
        BatteryOptimizationStatus.NOT_SUPPORTED -> InitializingScreen(modifier)
    }
}
