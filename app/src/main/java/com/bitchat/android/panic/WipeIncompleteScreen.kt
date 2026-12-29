package com.bitchat.android.panic

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.onboarding.OnboardingButton
import com.bitchat.android.onboarding.OnboardingPrompt
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Fail-closed recovery screen shown when a pending panic wipe could not be verified on startup.
 * No identity, database, or transport is started while this screen is displayed; the user can
 * retry the wipe cleanly without entering an Android crash loop.
 */
@Composable
fun WipeIncompleteScreen(
    onRetryWipe: () -> Unit,
    isRetrying: Boolean = false,
    modifier: Modifier = Modifier
) {
    BitchatScreenContainer(modifier = modifier) {
        OnboardingPrompt(
            modifier = Modifier.fillMaxSize(),
            icon = PaperIcons.CircleAlert,
            title = stringResource(R.string.wipe_incomplete_title),
            body = stringResource(R.string.wipe_incomplete_body),
            primary = OnboardingButton(
                label = stringResource(
                    if (isRetrying) R.string.wipe_incomplete_retrying else R.string.wipe_incomplete_retry
                ),
                onClick = onRetryWipe,
                style = PaperButtonStyle.Destructive
            ),
            isLoading = isRetrying,
            accent = LocalPaperPalette.current.accentRed
        )
    }
}
