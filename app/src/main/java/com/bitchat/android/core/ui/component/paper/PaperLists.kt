package com.bitchat.android.core.ui.component.paper

import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import java.util.Locale

/**
 * Tiny uppercase mono caption. Times, states, section headers, badges.
 *
 * Upper-casing happens here so translations keep their natural case in resources.
 */
@Composable
fun MonoLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalPaperPalette.current.inkFaint,
    style: TextStyle = PaperType.monoLabel,
    maxLines: Int = 1,
) {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    Text(
        text = text.uppercase(locale),
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Section label above a card or group, with an optional trailing action. */
@Composable
fun PaperSectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 4.dp, bottom = PaperSpacing.Label)
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MonoLabel(
            text = text,
            color = LocalPaperPalette.current.sectionLabel,
            style = PaperType.monoSection,
            modifier = Modifier.weight(1f),
        )
        PaperReveal(trailing, style = PaperRevealStyle.Inline) { shown ->
            Row(verticalAlignment = Alignment.CenterVertically) { shown() }
        }
    }
}

/**
 * A labelled card holding rows. Put [PaperRow]s inside and separate them with [PaperDivider].
 */
@Composable
fun PaperGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (title != null) PaperSectionHeader(title)
        PaperCard(modifier = Modifier.fillMaxWidth(), content = content)
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = LocalPaperPalette.current.inkFaint,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp),
            )
        }
    }
}

/** One row of a [PaperGroup]: leading glyph, title over subtitle, trailing control. */
@Composable
fun PaperRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    titleColor: Color = LocalPaperPalette.current.ink,
    subtitleMaxLines: Int = 2,
    subtitleColor: Color = LocalPaperPalette.current.inkMuted,
    /** Of a dot in front of the subtitle, for a state it tells. */
    subtitleDot: Color? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val palette = LocalPaperPalette.current
    val shownTitleColor by animatePaperColorAsState(
        targetValue = if (enabled) titleColor else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "paperRowTitle",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(
                if (onClick != null) {
                    Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = shownTitleColor,
                modifier = Modifier.easedTextHeight(),
            )
            PaperReveal(subtitle) { shown ->
                Row(
                    modifier = Modifier.padding(top = 2.dp).easedTextHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PaperReveal(subtitleDot, style = PaperRevealStyle.Inline) { color ->
                        PaperDot(color = color, modifier = Modifier.padding(end = 6.dp), size = 6.dp)
                    }
                    Text(
                        text = shown,
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        maxLines = subtitleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        trailing?.invoke()
    }
}

/** A switch-backed row inside a [PaperGroup] with merged `Role.Switch` semantics. */
@Composable
fun PaperToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    statusIndicator: (@Composable () -> Unit)? = null,
) {
    val palette = LocalPaperPalette.current
    val iconTint by animatePaperColorAsState(
        targetValue = if (enabled) palette.ink else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "paperToggleIcon",
    )
    val titleColor by animatePaperColorAsState(
        targetValue = if (enabled) palette.ink else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "paperToggleTitle",
    )
    val subtitleColor by animatePaperColorAsState(
        targetValue = if (enabled) palette.inkMuted else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "paperToggleSubtitle",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (icon != null) {
            PaperRowIcon(icon = icon, tint = iconTint)
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = titleColor,
                    // Measured after the indicator, so a long title wraps and leaves it room.
                    modifier = Modifier.weight(1f, fill = false),
                )
                PaperReveal(statusIndicator, style = PaperRevealStyle.Inline) { shown ->
                    Box(Modifier.padding(start = 8.dp)) { shown() }
                }
            }
            PaperReveal(subtitle) { shown ->
                Text(
                    text = shown,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                    modifier = Modifier.padding(top = 2.dp).easedTextHeight(),
                )
            }
        }
        PaperSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Width of the column every row glyph is centred in, so titles line up whatever the glyph. */
val PaperRowIconSlot = 24.dp

/** Space between a row's leading glyph and its text. */
val PaperRowIconGap = 14.dp

/** Divider inset that starts a rule under the text of a row led by a [PaperRowIcon]. */
val PaperRowIconInset = PaperSpacing.Card + PaperRowIconSlot + PaperRowIconGap

private val PaperRowIconSize = 22.dp

/**
 * Leading glyph for a [PaperRow]: a bare outline sitting directly on the card. No tile or tint
 * behind it, since the card is already a container; colour goes on the glyph itself, and only when
 * it says something (red for destructive, green for live).
 */
@Composable
fun PaperRowIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color = LocalPaperPalette.current.ink,
) {
    Box(modifier = modifier.size(PaperRowIconSlot), contentAlignment = Alignment.Center) {
        PaperSwap(icon to contentDescription, contentKey = { it.first }) { (shown, description) ->
            Icon(
                imageVector = shown,
                contentDescription = description,
                tint = tint,
                modifier = Modifier.size(PaperRowIconSize),
            )
        }
    }
}

/** Drawable-backed counterpart of [PaperRowIcon]. */
@Composable
fun PaperRowIcon(
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color = LocalPaperPalette.current.ink,
) {
    PaperRowIcon(ImageVector.vectorResource(iconRes), modifier, contentDescription, tint)
}

/** Stroke a [PaperHeroIcon] settles at, whatever its size. */
private val HeroStroke = 1.9.dp

/** Stroke of the glyph family as a fraction of its box: 1.5 on a 24 grid. */
private const val GLYPH_STROKE_RATIO = 1.5f / 24f

/**
 * A large bare glyph: the visual anchor of a page, a dialog or an empty state. It stands on the
 * page without a tile, and its stroke is held at [HeroStroke] so a big glyph stays as fine as the
 * list glyphs instead of thickening with size.
 */
@Composable
fun PaperHeroIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color = LocalPaperPalette.current.ink,
    size: Dp = PaperHeroIconSize,
) {
    val drawn = remember(icon, size) {
        icon.withStrokeScale((HeroStroke / (size * GLYPH_STROKE_RATIO)).coerceAtMost(1f))
    }
    Icon(
        imageVector = drawn,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size),
    )
}

/** Hero glyph at the centre or head of a full page. */
val PaperHeroIconSize = 56.dp

/** Hero glyph of an empty or loading state inside a page or card. */
val PaperEmptyIconSize = 36.dp

/** One-pixel rule. Inside cards, inset it to start under the row text. */
@Composable
fun PaperDivider(modifier: Modifier = Modifier, startInset: Dp = 0.dp) {
    Box(
        modifier = modifier
            .padding(start = startInset)
            .fillMaxWidth()
            .height(1.dp)
            .background(LocalPaperPalette.current.hairline),
    )
}

/**
 * [items] as the rows of a card, one below the other with a rule between them. They ease in, out
 * and to their new places like those of [PaperRevealEach].
 */
@Composable
fun <T : Any> PaperRevealRows(
    items: List<T>,
    itemKey: (T) -> Any,
    dividerInset: Dp = 0.dp,
    content: @Composable (T) -> Unit,
) {
    val keys = items.map(itemKey)
    PaperRevealEach(items, itemKey, container = { rows -> Column { rows() } }) { item ->
        val held = remember { booleanArrayOf(false) }
        // One on its way out keeps the rule it had.
        if (itemKey(item) in keys) held[0] = itemKey(item) != keys.first()
        Column {
            PaperReveal(visible = held[0]) { PaperDivider(startInset = dividerInset) }
            content(item)
        }
    }
}

/** A centred mono caption between two hairlines: day breaks, "new messages". */
@Composable
fun PaperRuleLabel(text: String, modifier: Modifier = Modifier, color: Color? = null) {
    val palette = LocalPaperPalette.current
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
        MonoLabel(
            text = text,
            color = color ?: palette.inkFaint,
            modifier = Modifier.padding(horizontal = 10.dp),
            style = PaperType.monoLabel.copy(letterSpacing = PaperType.monoSection.letterSpacing),
        )
        Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
    }
}

/** Identity or status dot. */
@Composable
fun PaperDot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Box(modifier = modifier.size(size).background(color, CircleShape))
}

/** Small mono pill: `E2E`, `2 HOPS`, `NEW`. */
@Composable
fun PaperBadge(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalPaperPalette.current.inkMuted,
    container: Color = LocalPaperPalette.current.sunken,
) {
    Box(
        modifier = modifier
            .background(container, PaperShapes.Chip)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        MonoLabel(text = text, color = color)
    }
}

/** Calm empty / loading state: a bare glyph (or spinner), a title, one line of help. */
@Composable
fun PaperEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    loading: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    PaperEmptyStateLayout(
        icon = icon,
        title = title,
        body = body,
        loading = loading,
        action = action,
        modifier = modifier,
    )
}

/** Drawable-backed counterpart of [PaperEmptyState]. */
@Composable
fun PaperEmptyState(
    @DrawableRes iconRes: Int,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    loading: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    PaperEmptyStateLayout(
        icon = ImageVector.vectorResource(iconRes),
        title = title,
        body = body,
        loading = loading,
        action = action,
        modifier = modifier,
    )
}

@Composable
private fun PaperEmptyStateLayout(
    icon: ImageVector,
    title: String,
    body: String?,
    loading: Boolean,
    action: (@Composable () -> Unit)?,
    modifier: Modifier,
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The spinner takes the glyph's box, so nothing below moves when loading ends.
        Box(Modifier.size(PaperEmptyIconSize), contentAlignment = Alignment.Center) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp,
                    color = palette.ink,
                    trackColor = Color.Transparent,
                )
            } else {
                PaperHeroIcon(icon = icon, tint = palette.inkMuted, size = PaperEmptyIconSize)
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = if (loading) palette.inkMuted else palette.ink,
            textAlign = TextAlign.Center,
        )
        if (!body.isNullOrBlank()) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(4.dp))
            action()
        }
    }
}
