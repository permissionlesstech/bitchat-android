package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Loading screen shown during app initialization after permissions are granted
 */
@Composable
fun InitializingScreen(modifier: Modifier) {
    OnboardingScaffold(modifier = modifier, centered = true) {
        OnboardingLoadingMark()
        Spacer(Modifier.height(28.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            OnboardingTitle(
                text = stringResource(R.string.initializing_mesh_network),
                modifier = Modifier.weight(1f, fill = false),
            )
            OnboardingBreathingDots(modifier = Modifier.padding(top = 4.dp))
        }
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
    OnboardingPrompt(
        modifier = modifier,
        icon = PaperIcons.CircleAlert,
        title = stringResource(R.string.setup_not_complete),
        body = errorMessage,
        primary = OnboardingButton(stringResource(R.string.try_again), onRetry),
        secondary = OnboardingButton(stringResource(R.string.open_settings), onOpenSettings),
        accent = LocalPaperPalette.current.accentRed
    )
}
