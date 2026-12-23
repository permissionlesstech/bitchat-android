package com.bitchat.android.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons

/**
 * Asks the user to turn location services on, or explains that the device has none.
 */
@Composable
fun LocationCheckScreen(
    modifier: Modifier,
    status: LocationStatus,
    onEnableLocation: () -> Unit,
    onSkip: () -> Unit,
    isLoading: Boolean = false
) {
    when (status) {
        LocationStatus.DISABLED -> OnboardingPrompt(
            modifier = modifier,
            icon = PaperIcons.MapPin,
            title = stringResource(R.string.location_off_title),
            body = stringResource(R.string.perm_location_desc) + " " +
                stringResource(R.string.location_privacy_note),
            primary = OnboardingButton(stringResource(R.string.open_location_settings), onEnableLocation),
            secondary = OnboardingButton(stringResource(R.string.skip), onSkip),
            isLoading = isLoading
        )
        LocationStatus.NOT_AVAILABLE -> OnboardingPrompt(
            modifier = modifier,
            icon = PaperIcons.MapPinOff,
            title = stringResource(R.string.location_services_unavailable),
            body = stringResource(R.string.perm_location_desc),
            primary = OnboardingButton(stringResource(R.string.continue_btn), onSkip)
        )
        LocationStatus.ENABLED -> InitializingScreen(modifier)
    }
}
