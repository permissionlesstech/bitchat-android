package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCallout
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Explanation screen shown before requesting background location permission.
 *
 * Bottom action layout matches the battery optimization skip screen so the
 * primary / check-again / skip buttons stay pixel-aligned across both screens.
 */
@Composable
fun BackgroundLocationPermissionScreen(
    modifier: Modifier,
    onContinue: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit
) {
    val palette = LocalPaperPalette.current

    OnboardingScaffold(
        modifier = modifier,
        actions = {
            OnboardingPrimaryButton(
                text = stringResource(R.string.grant_background_location),
                onClick = onContinue,
            )
            OnboardingSecondaryActions {
                OnboardingTextAction(
                    text = stringResource(R.string.check_again),
                    onClick = onRetry,
                )
                OnboardingTextAction(
                    text = stringResource(R.string.battery_optimization_skip),
                    onClick = onSkip,
                )
            }
        },
    ) {
        OnboardingPageHeader(
            eyebrow = stringResource(R.string.background_location_required_subtitle),
            title = stringResource(R.string.background_location_required_title),
            heroIcon = Icons.Outlined.LocationOn,
            heroContentDescription = stringResource(R.string.cd_location_services),
            body = stringResource(R.string.background_location_explanation),
        )

        PaperCallout(
            body = stringResource(R.string.background_location_settings_tip),
            icon = Icons.Outlined.Settings,
        )

        Spacer(Modifier.height(PaperSpacing.Group))

        OnboardingSectionLabel(text = stringResource(R.string.background_location_needs_for))
        OnboardingPointsCard(
            points = bulletPoints(
                text = stringResource(R.string.background_location_needs_bullets),
                icons = listOf(
                    Icons.Outlined.BluetoothSearching,
                    Icons.Outlined.RestartAlt,
                    Icons.Outlined.Hub,
                ),
                fallback = Icons.Outlined.LocationOn,
            ),
            footer = {
                // Privacy promise closes the card, in the positive accent.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PaperSpacing.Card, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Security,
                        contentDescription = stringResource(R.string.cd_privacy_protected),
                        tint = palette.accentGreen,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.background_location_privacy_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.ink,
                    )
                }
            },
        )
    }
}
