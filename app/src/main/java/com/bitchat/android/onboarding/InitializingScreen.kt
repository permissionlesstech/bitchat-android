package com.bitchat.android.onboarding

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTextButton
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * Calm progress state shown while permissions are requested and the mesh starts: the bitchat
 * mark inside a slow progress ring, with a short status line.
 */
@Composable
fun InitializingScreen(modifier: Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current

    // Gently pulsing trailing dots on the status title.
    val infiniteTransition = rememberInfiniteTransition(label = "loading")
    val dotCount = 3
    val animationDelay = 300
    val dots = (0 until dotCount).map { index ->
        val alpha by infiniteTransition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = animationDelay * dotCount),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(animationDelay * index)
            ),
            label = "dot_$index"
        )
        alpha
    }

    OnboardingLayout(modifier = modifier, centerContent = true) {
        Box(modifier = Modifier.size(136.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(128.dp),
                color = colorScheme.primary,
                trackColor = colorScheme.primary.copy(alpha = 0.12f),
                strokeWidth = 3.dp,
                strokeCap = StrokeCap.Round,
            )
            OnboardingAppMark(size = 88.dp)
        }

        Spacer(Modifier.height(32.dp))

        Row(
            modifier = Modifier.padding(horizontal = OnboardingTextMargin),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.initializing_mesh_network),
                style = MaterialTheme.typography.titleLarge,
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Row(modifier = Modifier.clearAndSetSemantics { }) {
                dots.forEach { alpha ->
                    Text(
                        text = stringResource(R.string.dot),
                        style = MaterialTheme.typography.titleLarge,
                        color = colorScheme.onSurface.copy(alpha = alpha),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.setting_up_bluetooth),
            style = MaterialTheme.typography.bodyLarge,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = OnboardingTextMargin),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.should_take_seconds),
            style = MaterialTheme.typography.bodySmall,
            color = palette.textTertiary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = OnboardingTextMargin),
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
    OnboardingLayout(
        modifier = modifier,
        centerContent = true,
        actions = {
            BitchatPrimaryButton(
                text = stringResource(R.string.try_again),
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth(),
            )
            BitchatTextButton(
                text = stringResource(R.string.open_settings),
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        OnboardingIllustration(
            icon = Icons.Rounded.ErrorOutline,
            contentDescription = stringResource(R.string.cd_error),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(28.dp))
        OnboardingTitleBlock(
            title = stringResource(R.string.setup_not_complete),
            body = errorMessage.takeIf { it.isNotBlank() },
        )
    }
}
