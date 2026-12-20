package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Loading screen shown during app initialization after permissions are granted
 */
@Composable
fun InitializingScreen(modifier: Modifier) {
    val palette = LocalBitchatPalette.current

    OnboardingCenteredFrame(modifier = modifier) {
        OnboardingLoadingMark()
        Spacer(Modifier.height(28.dp))

        // Headline with breathing dots in place of the old blinking periods.
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.initializing_mesh_network),
                style = MaterialTheme.typography.headlineSmall,
                color = palette.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false),
            )
            OnboardingBreathingDots(modifier = Modifier.padding(top = 4.dp))
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.setting_up_bluetooth),
            style = MaterialTheme.typography.bodyLarge,
            color = palette.inkMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.should_take_seconds),
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkFaint,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

/**
 * Error screen shown if initialization fails
 */
@Composable
fun InitializationErrorScreen(
    modifier: Modifier,
    errorMessage: String,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val palette = LocalBitchatPalette.current

    OnboardingCenteredFrame(
        modifier = modifier,
        actions = {
            OnboardingPrimaryButton(
                text = stringResource(R.string.try_again),
                onClick = onRetry,
            )
            OnboardingSecondaryActions {
                OnboardingTextAction(
                    text = stringResource(R.string.open_settings),
                    onClick = onOpenSettings,
                )
            }
        },
    ) {
        OnboardingStatus(
            title = stringResource(R.string.setup_not_complete),
            body = null,
            hero = {
                OnboardingHeroIcon(
                    icon = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = palette.accentRed,
                    lifted = false,
                )
            },
            extra = {
                if (errorMessage.isNotBlank()) {
                    PaperCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(PaperSpacing.Card)) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.inkMuted,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            },
        )
    }
}
