package com.bitchat.android.onboarding

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperHeroIconSize
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/*
 * Soft Paper building blocks shared by the onboarding screens and the wipe recovery screen.
 *
 * A step asks for one thing: the bitchat wordmark at the top, a line glyph, a headline and one
 * short explanation in the middle, and one ink pill pinned to the bottom. Hosts provide the
 * system bar insets.
 */

/** Horizontal inset of copy: the card margin plus a little air so text breathes. */
internal val OnboardingCopyInset = 8.dp

/** A button in the fixed action area of an onboarding screen. */
internal data class OnboardingButton(
    val label: String,
    val onClick: () -> Unit,
    val style: PaperButtonStyle = PaperButtonStyle.Primary,
)

/**
 * Shared onboarding layout: scrollable content above actions pinned to the bottom. The primary
 * button comes last, so it keeps the same position on every step and stays reachable on small
 * screens and with large text.
 */
@Composable
internal fun OnboardingScaffold(
    modifier: Modifier,
    primary: OnboardingButton? = null,
    secondary: OnboardingButton? = null,
    isLoading: Boolean = false,
    centered: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier = modifier) {
        // The glyph starts at one height on every step, whatever the text under it or the number of
        // buttons, so nothing jumps from step to step.
        val glyphTop = maxHeight * GLYPH_TOP_FRACTION
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = PaperSpacing.Screen)) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(top = 20.dp, bottom = 24.dp),
            ) {
                OnboardingWordmark()
                if (centered) Spacer(Modifier.height(glyphTop))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
                    content = content,
                )
            }
            if (primary != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (secondary != null) {
                        PaperButton(
                            text = secondary.label,
                            onClick = secondary.onClick,
                            style = PaperButtonStyle.Text,
                            enabled = !isLoading,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    PaperButton(
                        text = primary.label,
                        onClick = primary.onClick,
                        style = primary.style,
                        loading = isLoading,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private const val GLYPH_TOP_FRACTION = 0.2f

/** Onboarding step asking for a single thing: glyph, title, and a short explanation. */
@Composable
internal fun OnboardingPrompt(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    body: String? = null,
    primary: OnboardingButton? = null,
    secondary: OnboardingButton? = null,
    isLoading: Boolean = false,
    accent: Color = LocalPaperPalette.current.ink,
) {
    OnboardingScaffold(
        modifier = modifier,
        primary = primary,
        secondary = secondary,
        isLoading = isLoading,
        centered = true,
    ) {
        PaperHeroIcon(icon = icon, contentDescription = null, tint = accent)
        Spacer(Modifier.height(28.dp))
        OnboardingTitle(title)
        if (body != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = LocalPaperPalette.current.inkMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = OnboardingCopyInset),
            )
        }
    }
}

/** The centred headline of a step. */
@Composable
internal fun OnboardingTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        color = LocalPaperPalette.current.ink,
        textAlign = TextAlign.Center,
        modifier = modifier
            .padding(horizontal = OnboardingCopyInset)
            .semantics { heading() },
    )
}

/** The bitchat wordmark, the same at the top of every step. */
@Composable
internal fun OnboardingWordmark(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.app_name),
        style = PaperType.display,
        color = LocalPaperPalette.current.ink,
        modifier = modifier.padding(horizontal = OnboardingCopyInset),
    )
}

/** The calm loading mark: a thin ink spinner in the space a hero glyph would take. */
@Composable
internal fun OnboardingLoadingMark(modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = modifier.size(PaperHeroIconSize),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(36.dp),
            color = palette.ink,
            trackColor = palette.sunken,
            strokeWidth = 2.5.dp,
            strokeCap = StrokeCap.Round,
        )
    }
}

/** Three ink dots breathing in turn, appended to a loading line. */
@Composable
internal fun OnboardingBreathingDots(modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val transition = rememberInfiniteTransition(label = "onboarding_dots")
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            val alpha by transition.animateFloat(
                initialValue = 0.2f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 900),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(300 * index),
                ),
                label = "dot_$index",
            )
            PaperDot(color = palette.ink, size = 6.dp, modifier = Modifier.alpha(alpha))
        }
    }
}
