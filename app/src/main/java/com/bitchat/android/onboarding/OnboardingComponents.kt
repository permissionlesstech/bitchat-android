package com.bitchat.android.onboarding

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette

/*
 * Shared building blocks for the first-run flow. Every onboarding screen is either an
 * explanation page (scrolling body + sticky actions) or a centred status page (illustration,
 * title, body, actions); both are built from [OnboardingLayout].
 */

/** Horizontal margin for onboarding copy and the sticky action area. */
internal val OnboardingTextMargin: Dp = 24.dp

/**
 * Full-height onboarding page on the grouped background: a scrolling body and an optional
 * sticky action area. With [centerContent] the body is vertically centred while it fits and
 * scrolls once it doesn't (large font scales, small screens).
 */
@Composable
internal fun OnboardingLayout(
    modifier: Modifier,
    centerContent: Boolean = false,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollState = rememberScrollState()
    Column(modifier = modifier.fillMaxSize().background(LocalBitchatPalette.current.groupedBackground)) {
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .heightIn(min = maxHeight)
                    .padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = if (centerContent) Arrangement.Center else Arrangement.Top,
                content = content,
            )
        }
        if (actions != null) {
            // Hairline appears only while content is hidden under the sticky actions.
            val dividerAlpha by animateFloatAsState(
                targetValue = if (scrollState.canScrollForward) 1f else 0f,
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                label = "onboardingActionsDivider",
            )
            HorizontalDivider(
                modifier = Modifier.alpha(dividerAlpha),
                thickness = 0.5.dp,
                color = LocalBitchatPalette.current.cardDivider,
            )
            Column(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .padding(start = OnboardingTextMargin, end = OnboardingTextMargin, top = 12.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                content = actions,
            )
        }
    }
}

/** The bitchat mark: the launcher wordmark on a green rounded tile. */
@Composable
internal fun OnboardingAppMark(modifier: Modifier = Modifier, size: Dp = 88.dp) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(
                Brush.linearGradient(listOf(colors.primary, lerp(colors.primary, colors.scrim, 0.22f)))
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Adaptive-icon artwork: the visible area is 72/108 of the canvas, so draw it larger
        // and let the tile clip it, exactly like the launcher does.
        Image(
            painter = painterResource(R.drawable.ic_launcher_monochrome),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.onPrimary),
            modifier = Modifier.requiredSize(size * 1.5f),
        )
    }
}

/**
 * A soft two-ring disc with a glyph, used as the illustration of status pages. With
 * [showProgress] an indeterminate ring circles the glyph for "checking…" states.
 */
@Composable
internal fun OnboardingIllustration(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    showProgress: Boolean = false,
) {
    Box(
        modifier = modifier
            .size(136.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.07f)),
        contentAlignment = Alignment.Center,
    ) {
        if (showProgress) {
            CircularProgressIndicator(
                modifier = Modifier.size(116.dp),
                color = tint,
                trackColor = tint.copy(alpha = 0.12f),
                strokeWidth = 3.dp,
                strokeCap = StrokeCap.Round,
            )
        }
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(44.dp),
            )
        }
    }
}

/** Centred title and optional body copy under a mark or illustration. */
@Composable
internal fun OnboardingTitleBlock(
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    titleStyle: TextStyle = MaterialTheme.typography.headlineMedium,
    eyebrow: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = OnboardingTextMargin),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        eyebrow?.invoke()
        Text(
            text = title,
            style = titleStyle,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 440.dp).semantics { heading() },
        )
        if (body != null) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 440.dp),
            )
        }
    }
}

/**
 * Splits a bullet-list string resource ("• a\n• b" or "- a\n- b") into its items so it can
 * render as real rows instead of typed bullets.
 */
internal fun bulletItems(text: String): List<String> =
    text.lines()
        .map { it.trim().trimStart('•', '-', '*', '·').trim() }
        .filter { it.isNotEmpty() }

/** Section titles in strings end with a colon ("bitchat needs Bluetooth to:"); drop it. */
private fun sectionTitle(text: String): String = text.trim().trimEnd(':').trim()

/** A grouped card of check-marked rows built from a bullet-list string. */
@Composable
internal fun OnboardingChecklist(
    bullets: String,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    val items = bulletItems(bullets)
    GroupedSection(modifier = modifier.widthIn(max = 560.dp), title = title?.let(::sectionTitle)) {
        items.forEachIndexed { index, item ->
            if (index > 0) GroupedDivider(startInset = 50.dp)
            GroupedRow(
                title = item,
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                },
            )
        }
    }
}

/**
 * A card that states a promise: tinted icon tile, a short title and either a paragraph or a
 * bullet list (each bullet with a small check).
 */
@Composable
internal fun OnboardingPromiseCard(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    bullets: String? = null,
    tileColor: Color = MaterialTheme.colorScheme.primary,
) {
    val colors = MaterialTheme.colorScheme
    GroupedSection(
        modifier = modifier.widthIn(max = 560.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
            IconTile(icon = icon, color = tileColor, size = 36.dp, iconTint = tileGlyphColor(tileColor))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                if (body != null) {
                    Text(text = body, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                bullets?.let(::bulletItems)?.forEach { item ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.padding(top = 2.dp).size(16.dp),
                        )
                        Text(text = item, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/**
 * Glyph colour for an [IconTile]: brand-green tiles take the on-primary colour (dark on the
 * bright dark-theme green) so the glyph keeps contrast; other semantic tiles use white.
 */
@Composable
internal fun tileGlyphColor(tile: Color): Color =
    if (tile == MaterialTheme.colorScheme.primary) MaterialTheme.colorScheme.onPrimary else Color.White

/** Placeholder with the height of a primary button, shown while a system request is pending. */
@Composable
internal fun OnboardingBusyIndicator(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().heightIn(min = 50.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            modifier = Modifier.size(26.dp),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            strokeWidth = 2.5.dp,
            strokeCap = StrokeCap.Round,
        )
    }
}
