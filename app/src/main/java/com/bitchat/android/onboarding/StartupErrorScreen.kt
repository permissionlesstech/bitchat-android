package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Shown when the app itself failed to start. Missing permissions never lead here. */
@Composable
fun StartupErrorScreen(errorMessage: String, retrying: Boolean, onRetry: () -> Unit) {
    BitchatScreenContainer {
        OnboardingPrompt(
            modifier = Modifier.fillMaxSize(),
            icon = PaperIcons.CircleAlert,
            title = stringResource(R.string.setup_not_complete),
            body = errorMessage,
            primary = OnboardingButton(stringResource(R.string.try_again), onRetry),
            isLoading = retrying,
            accent = LocalPaperPalette.current.accentRed
        )
    }
}
