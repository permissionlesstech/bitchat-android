package com.bitchat.android.panic

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.onboarding.OnboardingCenteredFrame
import com.bitchat.android.onboarding.OnboardingHeroIcon
import com.bitchat.android.onboarding.OnboardingStatus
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
    val palette = LocalPaperPalette.current
    // Same status layout as onboarding's error step: paper to the edges, the wordmark on top, a
    // warm red glyph and plain-language headline in the middle, the one action at the bottom.
    OnboardingCenteredFrame(
        modifier = modifier.fillMaxSize(),
        actions = {
            PaperButton(
                text = stringResource(
                    if (isRetrying) R.string.wipe_incomplete_retrying else R.string.wipe_incomplete_retry
                ),
                onClick = onRetryWipe,
                style = PaperButtonStyle.Destructive,
                loading = isRetrying,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        OnboardingStatus(
            title = stringResource(R.string.wipe_incomplete_title),
            body = stringResource(R.string.wipe_incomplete_body),
            hero = {
                OnboardingHeroIcon(
                    icon = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = palette.accentRed,
                    lifted = false,
                )
            },
        )
    }
}
