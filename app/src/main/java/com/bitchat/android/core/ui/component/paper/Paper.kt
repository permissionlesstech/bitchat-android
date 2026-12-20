package com.bitchat.android.core.ui.component.paper

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.BitchatPalette
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType

/*
 * Soft Paper component kit.
 *
 * Principles, in order:
 *  1. Two tones. Paper behind, cards (or ink) in front. A screen should read in grey-scale first.
 *  2. Colour is information. Peer identity, the green "it worked" accent and the warm red of a
 *     failure are the only hues; decoration never gets one.
 *  3. Metadata whispers. Times, states and IDs are small uppercase mono labels *outside* the thing
 *     they describe, never inside the reading line.
 *  4. Soft depth. Cards lift with a diffuse shadow by day and a hairline by night; nothing has a
 *     hard border or a heavy fill.
 *  5. Big, calm targets. Primary actions are 48dp ink pills; icon buttons are 40dp paper circles.
 */

/** Shapes shared by every Soft Paper surface. */
object PaperShapes {
    val Card = RoundedCornerShape(22.dp)
    val CardSmall = RoundedCornerShape(16.dp)
    val Well = RoundedCornerShape(12.dp)
    val Chip = RoundedCornerShape(50)
    val Pill = RoundedCornerShape(50)
    val Sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
}

/** Spacing rhythm. Screens use these instead of ad-hoc numbers. */
object PaperSpacing {
    /** Outer margin of a screen or sheet. */
    val Screen: Dp = 16.dp
    /** Gap between stacked cards or groups. */
    val Group: Dp = 20.dp
    /** Inner padding of a card. */
    val Card: Dp = 16.dp
    /** Gap between a section label and its card. */
    val Label: Dp = 8.dp
}

/** How far a surface lifts off the paper. */
enum class PaperElevation(internal val shadow: Dp) {
    /** Sits flat; separated by colour alone. */
    Flat(0.dp),
    /** Cards, bubbles, grouped rows. */
    Raised(6.dp),
    /** Floating controls: the composer, icon buttons, the scroll-to-bottom pill. */
    Floating(12.dp),
}

/**
 * The single way to put a Soft Paper surface on screen: a diffuse tinted shadow by day, a
 * hairline outline by night (shadows vanish on charcoal), then the fill.
 */
fun Modifier.paperSurface(
    palette: BitchatPalette,
    shape: Shape = PaperShapes.Card,
    color: Color = palette.card,
    elevation: PaperElevation = PaperElevation.Raised,
): Modifier {
    val lifted = when {
        elevation == PaperElevation.Flat -> this
        palette.isDark -> this.border(1.dp, palette.hairline, shape)
        else -> this.shadow(
            elevation = elevation.shadow,
            shape = shape,
            clip = false,
            ambientColor = palette.shadow.copy(alpha = 0.05f),
            spotColor = palette.shadow.copy(alpha = 0.12f),
        )
    }
    return lifted.background(color, shape).clip(shape)
}

/** [paperSurface] reading the palette from the theme. */
@Composable
fun Modifier.paperCard(
    shape: Shape = PaperShapes.Card,
    color: Color? = null,
    elevation: PaperElevation = PaperElevation.Raised,
): Modifier {
    val palette = LocalBitchatPalette.current
    return paperSurface(palette, shape, color ?: palette.card, elevation)
}

/** A white (or lifted charcoal) card on the paper. */
@Composable
fun PaperCard(
    modifier: Modifier = Modifier,
    shape: Shape = PaperShapes.Card,
    color: Color? = null,
    elevation: PaperElevation = PaperElevation.Raised,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.985f)
    Column(
        modifier = modifier
            .then(if (onClick != null) Modifier.scale(scale) else Modifier)
            .paperCard(shape, color, elevation)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
                } else {
                    Modifier
                }
            )
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Tiny uppercase mono caption. Times, states, section headers, badges.
 *
 * Upper-casing happens here so translations keep their natural case in resources.
 */
@Composable
fun MonoLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalBitchatPalette.current.inkFaint,
    style: TextStyle = PaperType.monoLabel,
    maxLines: Int = 1,
) {
    Text(
        text = text.uppercase(),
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
        MonoLabel(text = text, style = PaperType.monoSection, modifier = Modifier.weight(1f))
        trailing?.invoke(this)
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
                color = LocalBitchatPalette.current.inkFaint,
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
    titleColor: Color = LocalBitchatPalette.current.ink,
    subtitleMaxLines: Int = 2,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) titleColor else palette.inkFaint,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    maxLines = subtitleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Leading glyph tile for a [PaperRow]: an icon in a soft rounded well. */
@Composable
fun PaperRowIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = LocalBitchatPalette.current.ink,
    container: Color = LocalBitchatPalette.current.sunken,
) {
    Box(
        modifier = modifier
            .size(36.dp)
            .background(container, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
    }
}

/** One-pixel rule. Inside cards, inset it to start under the row text. */
@Composable
fun PaperDivider(modifier: Modifier = Modifier, startInset: Dp = 0.dp) {
    Box(
        modifier = modifier
            .padding(start = startInset)
            .fillMaxWidth()
            .height(1.dp)
            .background(LocalBitchatPalette.current.hairline),
    )
}

/** A centred mono caption between two hairlines: day breaks, "new messages". */
@Composable
fun PaperRuleLabel(text: String, modifier: Modifier = Modifier, color: Color? = null) {
    val palette = LocalBitchatPalette.current
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
        MonoLabel(text = text, color = color ?: palette.inkFaint, modifier = Modifier.padding(horizontal = 10.dp), style = PaperType.monoLabel.copy(letterSpacing = PaperType.monoSection.letterSpacing))
        Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
    }
}

/** Identity or status dot. */
@Composable
fun PaperDot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Box(modifier = modifier.size(size).background(color, CircleShape))
}

/** Visual weight of a [PaperButton]. */
enum class PaperButtonStyle {
    /** Solid ink pill: the one main action on a screen. */
    Primary,
    /** Ink outline: the alternative action. */
    Secondary,
    /** Sunken well fill: low-emphasis actions inside cards. */
    Tonal,
    /** Warm red fill: irreversible actions. */
    Destructive,
    /** No container. */
    Text,
}

/** A 48dp pill button. */
@Composable
fun PaperButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PaperButtonStyle = PaperButtonStyle.Primary,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    compact: Boolean = false,
) {
    val palette = LocalBitchatPalette.current
    val (container, content, border) = when (style) {
        PaperButtonStyle.Primary -> Triple(palette.ink, palette.onInk, null)
        PaperButtonStyle.Secondary -> Triple(Color.Transparent, palette.ink, BorderStroke(1.5.dp, palette.ink))
        PaperButtonStyle.Tonal -> Triple(palette.sunken, palette.ink, null)
        // The night red is a light coral: white on it is too faint, so it takes dark ink instead.
        PaperButtonStyle.Destructive -> Triple(
            palette.accentRed,
            if (palette.isDark) palette.onInk else Color.White,
            null,
        )
        PaperButtonStyle.Text -> Triple(Color.Transparent, palette.ink, null)
    }
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.96f)
    val alpha = if (enabled) 1f else 0.38f
    Row(
        modifier = modifier
            .scale(scale)
            .heightIn(min = if (compact) 36.dp else 48.dp)
            .clip(PaperShapes.Pill)
            .background(container.copy(alpha = container.alpha * alpha), PaperShapes.Pill)
            .then(if (border != null) Modifier.border(border.width, palette.ink.copy(alpha = alpha), PaperShapes.Pill) else Modifier)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = if (compact) 14.dp else 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = content.copy(alpha = alpha), modifier = Modifier.size(if (compact) 16.dp else 18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = if (compact) MaterialTheme.typography.labelMedium.copy(fontWeight = MaterialTheme.typography.labelLarge.fontWeight) else MaterialTheme.typography.labelLarge,
            color = content.copy(alpha = alpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A round icon button. By default a paper circle lifted off the page, the way the header and
 * composer controls look; pass [filled] for the solid ink variant (send, mic).
 */
@Composable
fun PaperIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 19.dp,
    filled: Boolean = false,
    elevated: Boolean = true,
    enabled: Boolean = true,
    tint: Color? = null,
    container: Color? = null,
) {
    val palette = LocalBitchatPalette.current
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    val bg = container ?: if (filled) palette.ink else palette.card
    val fg = tint ?: if (filled) palette.onInk else palette.ink
    Box(
        modifier = modifier
            .scale(scale)
            .size(size)
            .then(
                if (elevated && !filled) {
                    Modifier.paperSurface(palette, CircleShape, bg, PaperElevation.Raised)
                } else {
                    Modifier.clip(CircleShape).background(bg, CircleShape)
                }
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) fg else fg.copy(alpha = 0.38f),
            modifier = Modifier.size(iconSize),
        )
    }
}

/** Selectable capsule for filters and segmented choices. Selected = ink fill. */
@Composable
fun PaperChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val palette = LocalBitchatPalette.current
    val bg by animateColorAsState(if (selected) palette.ink else palette.card, tween(BitchatMotion.STANDARD_MS), label = "chipBg")
    val fg by animateColorAsState(if (selected) palette.onInk else palette.ink, tween(BitchatMotion.STANDARD_MS), label = "chipFg")
    Row(
        modifier = modifier
            .height(34.dp)
            .paperSurface(palette, PaperShapes.Chip, bg, if (selected) PaperElevation.Flat else PaperElevation.Raised)
            .clickable(enabled = enabled, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) Icon(leadingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        Text(text = text, style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 1)
    }
}

/**
 * A row of mutually exclusive options in one sunken track, the selected one lifted as a card.
 * For two to four short options (theme, transcript style, scopes).
 */
@Composable
fun <T> PaperSegmented(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.sunken, PaperShapes.Pill)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .then(
                        if (isSelected) Modifier.paperSurface(palette, PaperShapes.Pill, palette.card, PaperElevation.Raised)
                        else Modifier.clip(PaperShapes.Pill)
                    )
                    .clickable(role = Role.RadioButton) { onSelect(option) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label(option),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (isSelected) MaterialTheme.typography.labelLarge.fontWeight else MaterialTheme.typography.labelMedium.fontWeight),
                    color = if (isSelected) palette.ink else palette.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Small mono pill: `E2E`, `2 HOPS`, `NEW`. */
@Composable
fun PaperBadge(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalBitchatPalette.current.inkMuted,
    container: Color = LocalBitchatPalette.current.sunken,
) {
    Box(
        modifier = modifier
            .background(container, PaperShapes.Chip)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        MonoLabel(text = text, color = color)
    }
}

/** Ink-on-ink switch: no colour for a setting that is merely on. */
@Composable
fun PaperSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalBitchatPalette.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = palette.onInk,
            checkedTrackColor = palette.ink,
            checkedBorderColor = palette.ink,
            uncheckedThumbColor = palette.card,
            uncheckedTrackColor = palette.sunken,
            uncheckedBorderColor = palette.hairline,
            disabledCheckedTrackColor = palette.ink.copy(alpha = 0.3f),
            disabledUncheckedTrackColor = palette.sunken.copy(alpha = 0.6f),
        ),
    )
}

/** Colours for Material outlined text fields on paper: a white well with a hairline. */
@Composable
fun paperTextFieldColors(): TextFieldColors {
    val palette = LocalBitchatPalette.current
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = palette.card,
        unfocusedContainerColor = palette.card,
        disabledContainerColor = palette.sunken,
        focusedBorderColor = palette.ink,
        unfocusedBorderColor = palette.hairline,
        cursorColor = palette.ink,
        focusedTextColor = palette.ink,
        unfocusedTextColor = palette.ink,
        focusedPlaceholderColor = palette.inkFaint,
        unfocusedPlaceholderColor = palette.inkFaint,
        focusedLabelColor = palette.inkMuted,
        unfocusedLabelColor = palette.inkFaint,
        focusedLeadingIconColor = palette.inkMuted,
        unfocusedLeadingIconColor = palette.inkFaint,
        focusedTrailingIconColor = palette.inkMuted,
        unfocusedTrailingIconColor = palette.inkFaint,
        errorBorderColor = palette.accentRed,
        errorCursorColor = palette.accentRed,
    )
}

/** Thin ink progress bar, for sends and downloads. */
@Composable
fun PaperProgressBar(fraction: Float, modifier: Modifier = Modifier, color: Color? = null) {
    val palette = LocalBitchatPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(PaperShapes.Pill)
            .background(palette.sunken),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(3.dp)
                .background(color ?: palette.ink, PaperShapes.Pill),
        )
    }
}

/** Calm empty state: a glyph in a well, a title, one line of help. */
@Composable
fun PaperEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val palette = LocalBitchatPalette.current
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(52.dp).background(palette.sunken, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = palette.inkMuted, modifier = Modifier.size(24.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium, color = palette.ink)
        if (body != null) {
            Text(body, style = MaterialTheme.typography.bodyMedium, color = palette.inkMuted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        if (action != null) {
            Spacer(Modifier.height(4.dp))
            action()
        }
    }
}

/** Provides ink as the content colour, for icons placed directly on paper. */
@Composable
fun ProvideInk(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides LocalBitchatPalette.current.ink, content = content)
}

/** One button of a [PaperAlertDialog]. */
data class PaperDialogAction(
    val text: String,
    val onClick: () -> Unit,
    val style: PaperButtonStyle = PaperButtonStyle.Primary,
    val enabled: Boolean = true,
)

/**
 * The app's dialog: a white card (lifted charcoal at night) with a sans title, muted body and
 * pill buttons. Use [content] for custom bodies such as text fields; it replaces [text].
 */
@Composable
fun PaperAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirm: PaperDialogAction,
    modifier: Modifier = Modifier,
    text: String? = null,
    dismiss: PaperDialogAction? = null,
    icon: ImageVector? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val palette = LocalBitchatPalette.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        containerColor = palette.card,
        tonalElevation = 0.dp,
        iconContentColor = palette.ink,
        titleContentColor = palette.ink,
        textContentColor = palette.inkMuted,
        icon = icon?.let { { PaperRowIcon(it) } },
        title = { Text(title, style = PaperType.title) },
        text = if (content != null || text != null) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (content != null) content() else Text(text!!, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            null
        },
        confirmButton = {
            PaperButton(
                text = confirm.text,
                onClick = confirm.onClick,
                style = confirm.style,
                enabled = confirm.enabled,
                compact = true,
            )
        },
        dismissButton = dismiss?.let {
            {
                PaperButton(
                    text = it.text,
                    onClick = it.onClick,
                    style = it.style,
                    enabled = it.enabled,
                    compact = true,
                )
            }
        },
    )
}
