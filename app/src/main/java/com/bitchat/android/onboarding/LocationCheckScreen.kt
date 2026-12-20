package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTextButton

/**
 * Screen shown when checking location services status or requesting location services enable
 */
@Composable
fun LocationCheckScreen(
    modifier: Modifier,
    status: LocationStatus,
    onEnableLocation: () -> Unit,
    onRetry: () -> Unit,
    isLoading: Boolean = false
) {
    when (status) {
        LocationStatus.DISABLED -> LocationDisabledContent(
            modifier = modifier,
            onEnableLocation = onEnableLocation,
            onRetry = onRetry,
            isLoading = isLoading
        )
        LocationStatus.NOT_AVAILABLE -> LocationNotAvailableContent(modifier = modifier)
        LocationStatus.ENABLED -> LocationCheckingContent(modifier = modifier)
    }
}

@Composable
private fun LocationDisabledContent(
    modifier: Modifier,
    onEnableLocation: () -> Unit,
    onRetry: () -> Unit,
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
                    text = stringResource(R.string.open_location_settings),
                    onClick = onEnableLocation,
                    modifier = Modifier.fillMaxWidth(),
                )
                BitchatTextButton(
                    text = stringResource(R.string.check_again),
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    ) {
        OnboardingIllustration(
            icon = Icons.Rounded.LocationOn,
            contentDescription = stringResource(R.string.cd_location_services),
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(title = stringResource(R.string.location_services_required))
        Spacer(Modifier.height(28.dp))
        OnboardingPromiseCard(
            icon = Icons.Rounded.Shield,
            title = stringResource(R.string.privacy_first),
            body = stringResource(R.string.location_explanation),
        )
        Spacer(Modifier.height(24.dp))
        OnboardingChecklist(
            title = stringResource(R.string.location_needs_for),
            bullets = stringResource(R.string.location_needs_bullets),
        )
    }
}

@Composable
private fun LocationNotAvailableContent(modifier: Modifier) {
    OnboardingLayout(modifier = modifier, centerContent = true) {
        OnboardingIllustration(
            icon = Icons.Rounded.LocationOff,
            contentDescription = stringResource(R.string.cd_error),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.location_services_unavailable),
            body = stringResource(R.string.location_unavailable_explanation),
        )
    }
}

@Composable
private fun LocationCheckingContent(modifier: Modifier) {
    OnboardingLayout(modifier = modifier, centerContent = true) {
        OnboardingIllustration(
            icon = Icons.Rounded.LocationOn,
            contentDescription = null,
            showProgress = true,
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.checking_location_services),
            titleStyle = MaterialTheme.typography.titleLarge,
        )
    }
}
