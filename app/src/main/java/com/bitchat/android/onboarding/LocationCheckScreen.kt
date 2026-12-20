package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.LocalPaperPalette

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
        LocationStatus.DISABLED -> {
            LocationDisabledContent(
                modifier = modifier,
                onEnableLocation = onEnableLocation,
                onRetry = onRetry,
                isLoading = isLoading
            )
        }
        LocationStatus.NOT_AVAILABLE -> {
            LocationNotAvailableContent(modifier = modifier)
        }
        LocationStatus.ENABLED -> {
            LocationCheckingContent(modifier = modifier)
        }
    }
}

@Composable
private fun LocationDisabledContent(
    modifier: Modifier,
    onEnableLocation: () -> Unit,
    onRetry: () -> Unit,
    isLoading: Boolean
) {
    val palette = LocalPaperPalette.current
    OnboardingScaffold(
        modifier = modifier,
        actions = {
            OnboardingPrimaryButton(
                text = stringResource(R.string.open_location_settings),
                onClick = onEnableLocation,
                loading = isLoading,
            )
            // Checking again is hidden while the settings round-trip is in flight.
            if (!isLoading) {
                OnboardingSecondaryActions {
                    OnboardingTextAction(
                        text = stringResource(R.string.check_again),
                        onClick = onRetry,
                    )
                }
            }
        },
    ) {
        OnboardingPageHeader(
            title = stringResource(R.string.location_services_required),
            heroIcon = Icons.Outlined.LocationOn,
            heroContentDescription = stringResource(R.string.cd_location_services),
            body = stringResource(R.string.location_needs_for),
        )
        OnboardingPointsCard(
            points = bulletPoints(
                text = stringResource(R.string.location_needs_bullets),
                icons = listOf(
                    Icons.Outlined.BluetoothSearching,
                    Icons.Outlined.PersonSearch,
                    Icons.Outlined.TravelExplore,
                    Icons.Outlined.VisibilityOff,
                ),
                fallback = Icons.Outlined.LocationOn,
            ),
        )

        Spacer(Modifier.height(PaperSpacing.Group))

        // Privacy assurance
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(PaperSpacing.Card),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                PaperRowIcon(
                    icon = Icons.Outlined.Security,
                    contentDescription = stringResource(R.string.cd_privacy),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.privacy_first),
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.ink,
                    )
                    Text(
                        text = stringResource(R.string.location_explanation),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun LocationNotAvailableContent(modifier: Modifier) {
    val palette = LocalPaperPalette.current
    OnboardingCenteredFrame(modifier = modifier) {
        OnboardingStatus(
            title = stringResource(R.string.location_services_unavailable),
            body = stringResource(R.string.location_unavailable_explanation),
            hero = {
                OnboardingHeroIcon(
                    icon = Icons.Outlined.ErrorOutline,
                    contentDescription = stringResource(R.string.cd_error),
                    tint = palette.accentRed,
                    lifted = false,
                )
            },
        )
    }
}

@Composable
private fun LocationCheckingContent(modifier: Modifier) {
    OnboardingCenteredFrame(modifier = modifier) {
        OnboardingStatus(
            title = stringResource(R.string.checking_location_services),
            body = null,
            hero = { OnboardingLoadingMark() },
        )
    }
}
