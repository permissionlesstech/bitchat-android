package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTextButton
import com.bitchat.android.core.ui.component.polished.StatusPill
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Explanation screen shown before requesting background location permission.
 *
 * Its action area matches the battery optimization screen: one primary action, then
 * "check again" and "skip for now" as text buttons side by side.
 */
@Composable
fun BackgroundLocationPermissionScreen(
    modifier: Modifier,
    onContinue: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit
) {
    OnboardingLayout(
        modifier = modifier,
        centerContent = true,
        actions = {
            BitchatPrimaryButton(
                text = stringResource(R.string.grant_background_location),
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BitchatTextButton(
                    text = stringResource(R.string.check_again),
                    onClick = onRetry,
                    modifier = Modifier.weight(1f),
                )
                BitchatTextButton(
                    text = stringResource(R.string.battery_optimization_skip),
                    onClick = onSkip,
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) {
        OnboardingIllustration(
            icon = Icons.Rounded.MyLocation,
            contentDescription = stringResource(R.string.cd_location_services),
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.background_location_required_title),
            body = stringResource(R.string.background_location_explanation),
            eyebrow = {
                StatusPill(
                    text = stringResource(R.string.background_location_required_subtitle),
                    color = MaterialTheme.colorScheme.primary,
                )
            },
        )
        Spacer(Modifier.height(28.dp))
        OnboardingPromiseCard(
            icon = Icons.Rounded.Settings,
            title = stringResource(R.string.background_location_settings_tip),
            tileColor = LocalBitchatPalette.current.link,
        )
        Spacer(Modifier.height(24.dp))
        OnboardingChecklist(
            title = stringResource(R.string.background_location_needs_for),
            bullets = stringResource(R.string.background_location_needs_bullets),
        )
        Spacer(Modifier.height(24.dp))
        OnboardingPromiseCard(
            icon = Icons.Rounded.Shield,
            title = stringResource(R.string.cd_privacy_protected),
            body = stringResource(R.string.background_location_privacy_note),
        )
    }
}
