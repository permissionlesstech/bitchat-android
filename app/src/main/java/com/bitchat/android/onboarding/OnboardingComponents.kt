package com.bitchat.android.onboarding

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType

/*
 * Soft Paper building blocks shared by the onboarding screens.
 *
 * Every onboarding step has the same anatomy: a small mono wordmark, a hero glyph in a soft well,
 * a large sans headline with a calm muted explanation, the reasons as a grouped card of rows, and
 * one ink pill pinned to the bottom with a quiet text action for the alternative.
 */

/** Horizontal inset of headline copy: the card margin plus a little air so text breathes. */
private val CopyInset = 8.dp

/** Divider inset that starts under a row's text: card padding + icon tile + icon gap. */
internal val OnboardingRowDividerInset: Dp = PaperSpacing.Card + 36.dp + 14.dp

/**
 * Full-screen onboarding frame: scrollable content above, actions pinned to the bottom.
 *
 * When [centered] is true the content is vertically centred in the available space (status and
 * loading states); otherwise it reads top-down like a page.
 */
@Composable
internal fun OnboardingScaffold(
    modifier: Modifier,
    centered: Boolean = false,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.background(LocalBitchatPalette.current.paper)) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = if (centered) Alignment.Center else Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = PaperSpacing.Screen)
                    .padding(top = 20.dp, bottom = 24.dp),
                horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
                content = content,
            )
        }
        if (actions != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PaperSpacing.Screen)
                    .padding(top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = actions,
            )
        }
    }
}

/** The quiet bitchat wordmark that sits at the top of every onboarding step. */
@Composable
internal fun OnboardingWordmark(modifier: Modifier = Modifier) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier.padding(horizontal = CopyInset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PaperDot(color = palette.ink, size = 7.dp)
        Text(
            text = stringResource(R.string.app_name),
            style = PaperType.monoValue.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
            color = palette.ink,
        )
    }
}

/** A glyph in a soft rounded well: the visual anchor above a headline. */
@Composable
internal fun OnboardingHeroIcon(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalBitchatPalette.current.ink,
    lifted: Boolean = true,
) {
    val palette = LocalBitchatPalette.current
    Box(
        modifier = modifier
            .size(64.dp)
            .then(
                if (lifted) {
                    Modifier.paperCardWell()
                } else {
                    Modifier.background(palette.sunken, RoundedCornerShape(20.dp))
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(30.dp),
        )
    }
}

/** A lifted card-coloured tile for hero glyphs and the loading mark. */
@Composable
private fun Modifier.paperCardWell(): Modifier =
    paperSurface(LocalBitchatPalette.current, RoundedCornerShape(20.dp))

/**
 * Eyebrow, headline and explanation. Left-aligned for reading screens, centred for states.
 */
@Composable
internal fun OnboardingHeadline(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    body: String? = null,
    centered: Boolean = false,
    large: Boolean = true,
) {
    val palette = LocalBitchatPalette.current
    val align = if (centered) TextAlign.Center else TextAlign.Start
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = CopyInset),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (eyebrow != null) {
            MonoLabel(text = eyebrow, style = PaperType.monoSection, maxLines = 2)
        }
        Text(
            text = title,
            style = if (large) PaperType.display else MaterialTheme.typography.headlineSmall,
            color = palette.ink,
            textAlign = align,
            modifier = Modifier.semantics { heading() },
        )
        if (body != null) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.inkMuted,
                textAlign = align,
            )
        }
    }
}

/**
 * A mono section label above a card, optionally led by a tiny glyph that keeps the screen's
 * original content description for accessibility.
 */
@Composable
internal fun OnboardingSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconContentDescription: String? = null,
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 4.dp, bottom = PaperSpacing.Label)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = iconContentDescription,
                tint = palette.inkFaint,
                modifier = Modifier.size(14.dp),
            )
        }
        MonoLabel(text = text, style = PaperType.monoSection, maxLines = 2)
    }
}

/** One explanation point. */
internal data class OnboardingPoint(
    val text: String,
    val icon: ImageVector,
    val subtitle: String? = null,
    val iconContentDescription: String? = null,
    val trailing: (@Composable () -> Unit)? = null,
)

/**
 * Splits a bulleted resource string ("• one\n• two") into its points, dropping the bullet glyphs
 * so each point can be its own row. Translations keep the bullet-per-line convention.
 */
internal fun bulletPoints(text: String): List<String> =
    text.split('\n')
        .map { it.trim().trimStart('•', '-', '–', '—', '*', '·', '・').trim() }
        .filter { it.isNotEmpty() }

/** Pairs each bullet with an icon by position, falling back to [fallback] for extra lines. */
internal fun bulletPoints(text: String, icons: List<ImageVector>, fallback: ImageVector): List<OnboardingPoint> =
    bulletPoints(text).mapIndexed { index, line -> OnboardingPoint(line, icons.getOrElse(index) { fallback }) }

/** Explanation points as rows in one card, separated by inset hairlines. */
@Composable
internal fun OnboardingPointsCard(
    points: List<OnboardingPoint>,
    modifier: Modifier = Modifier,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
) {
    PaperCard(modifier = modifier.fillMaxWidth()) {
        points.forEachIndexed { index, point ->
            if (index > 0) PaperDivider(startInset = OnboardingRowDividerInset)
            OnboardingPointRow(point)
        }
        if (footer != null) {
            PaperDivider()
            footer()
        }
    }
}

@Composable
private fun OnboardingPointRow(point: OnboardingPoint) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        OnboardingRowIcon(icon = point.icon, contentDescription = point.iconContentDescription)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = point.text,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.ink,
            )
            if (point.subtitle != null) {
                Text(
                    text = point.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                )
            }
        }
        point.trailing?.invoke()
    }
}

/**
 * The kit's row tile, with room for a content description so screens keep the labels their
 * icons always had.
 */
@Composable
internal fun OnboardingRowIcon(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalBitchatPalette.current.ink,
) {
    Box(
        modifier = modifier
            .size(36.dp)
            .background(LocalBitchatPalette.current.sunken, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(19.dp))
    }
}

/** A sunken callout for a practical tip inside the flow ("choose Allow all the time"). */
@Composable
internal fun OnboardingCallout(
    text: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.sunken, PaperShapes.CardSmall)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = palette.inkMuted, modifier = Modifier.size(18.dp))
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = palette.ink)
    }
}

/** Thin ink spinner on a sunken track. */
@Composable
internal fun OnboardingSpinner(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    color: Color = LocalBitchatPalette.current.ink,
    trackColor: Color = LocalBitchatPalette.current.sunken,
) {
    CircularProgressIndicator(
        modifier = modifier.size(size),
        color = color,
        trackColor = trackColor,
        strokeWidth = 2.5.dp,
        strokeCap = StrokeCap.Round,
    )
}

/** A spinner resting in a lifted paper tile: the calm loading mark. */
@Composable
internal fun OnboardingLoadingMark(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(72.dp)
            .paperCardWell(),
        contentAlignment = Alignment.Center,
    ) {
        OnboardingSpinner()
    }
}

/** Three ink dots breathing in turn, appended to a loading line. */
@Composable
internal fun OnboardingBreathingDots(modifier: Modifier = Modifier) {
    val palette = LocalBitchatPalette.current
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

/**
 * The main action. While [loading], it stays in place as a disabled ink pill with a spinner so
 * the layout never jumps and nothing can be tapped twice.
 */
@Composable
internal fun OnboardingPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    if (!loading) {
        PaperButton(
            text = text,
            onClick = onClick,
            style = PaperButtonStyle.Primary,
            modifier = modifier.fillMaxWidth(),
        )
        return
    }
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(palette.ink.copy(alpha = 0.38f), PaperShapes.Pill)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        OnboardingSpinner(size = 16.dp, color = palette.onInk, trackColor = Color.Transparent)
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = palette.onInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Quiet secondary actions, side by side, under the primary pill. */
@Composable
internal fun OnboardingSecondaryActions(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** A quiet text action that fills its share of a row and keeps a 48dp target. */
@Composable
internal fun RowScope.OnboardingTextAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    PaperButton(
        text = text,
        onClick = onClick,
        style = PaperButtonStyle.Text,
        enabled = enabled,
        modifier = Modifier.weight(1f),
    )
}

/**
 * Centred status layout for checking, success and unsupported states: hero (or loading mark),
 * headline and body, with optional extra content underneath.
 */
@Composable
internal fun ColumnScope.OnboardingStatus(
    title: String,
    body: String?,
    hero: @Composable () -> Unit,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
) {
    hero()
    Spacer(Modifier.height(28.dp))
    OnboardingHeadline(title = title, body = body, centered = true, large = false)
    if (extra != null) {
        Spacer(Modifier.height(24.dp))
        extra()
    }
}

/** Page header for reading-style steps: wordmark, hero glyph, headline. */
@Composable
internal fun ColumnScope.OnboardingPageHeader(
    title: String,
    heroIcon: ImageVector,
    heroContentDescription: String?,
    eyebrow: String? = null,
    body: String? = null,
) {
    OnboardingWordmark()
    Spacer(Modifier.height(36.dp))
    OnboardingHeroIcon(
        icon = heroIcon,
        contentDescription = heroContentDescription,
        modifier = Modifier.padding(start = CopyInset),
    )
    Spacer(Modifier.height(24.dp))
    OnboardingHeadline(title = title, eyebrow = eyebrow, body = body)
    Spacer(Modifier.height(28.dp))
}

/** Fills the remaining height of a centred status layout so the wordmark stays at the top. */
@Composable
internal fun OnboardingCenteredFrame(
    modifier: Modifier,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.background(LocalBitchatPalette.current.paper)) {
        OnboardingWordmark(
            modifier = Modifier
                .padding(horizontal = PaperSpacing.Screen)
                .padding(top = 20.dp),
        )
        OnboardingScaffold(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize(),
            centered = true,
            actions = actions,
            content = content,
        )
    }
}
