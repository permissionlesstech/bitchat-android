package com.bitchat.android.onboarding

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R

/**
 * Asks the user to turn location services on, or explains that the device has none.
 */
@Composable
fun LocationCheckScreen(
    modifier: Modifier,
    status: LocationStatus,
    onEnableLocation: () -> Unit,
    isLoading: Boolean = false
) {
    when (status) {
        LocationStatus.DISABLED -> OnboardingPrompt(
            modifier = modifier,
            icon = Icons.Outlined.LocationOn,
            title = stringResource(R.string.location_services_required),
            body = stringResource(R.string.perm_location_desc) + " " +
                stringResource(R.string.location_privacy_note),
            primary = OnboardingButton(stringResource(R.string.open_location_settings), onEnableLocation),
            isLoading = isLoading
        )
        LocationStatus.NOT_AVAILABLE -> OnboardingPrompt(
            modifier = modifier,
            icon = Icons.Outlined.LocationOff,
            title = stringResource(R.string.location_services_unavailable),
            body = stringResource(R.string.perm_location_desc)
        )
        LocationStatus.ENABLED -> InitializingScreen(modifier)
    }
}
