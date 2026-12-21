package com.bitchat.android.onboarding

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R

/**
 * Explains background location before Android sends the user to its settings page.
 */
@Composable
fun BackgroundLocationPermissionScreen(
    modifier: Modifier,
    onContinue: () -> Unit,
    onSkip: () -> Unit
) {
    OnboardingPrompt(
        modifier = modifier,
        icon = Icons.Outlined.LocationOn,
        title = stringResource(R.string.perm_type_background_location),
        body = stringResource(R.string.perm_background_location_desc) + " " +
            stringResource(R.string.location_privacy_note) + "\n\n" +
            stringResource(R.string.background_location_settings_tip),
        primary = OnboardingButton(stringResource(R.string.continue_btn), onContinue),
        secondary = OnboardingButton(stringResource(R.string.skip), onSkip)
    )
}
