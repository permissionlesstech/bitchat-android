package com.bitchat.android.core.ui.component.paper

import com.bitchat.android.ui.theme.animatePaperColorAsState
import com.bitchat.android.ui.theme.BitchatMotion
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.rememberPressScale
import com.bitchat.android.ui.theme.LocalPaperPalette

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

/**
 * A 48dp pill button (36dp visual height when [compact] is true, inside a 48dp minimum touch
 * target). When [loading] is true the button keeps its container style, shows an inline spinner,
 * and disables clicks so state transitions never flash styles.
 */
@Composable
fun PaperButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: PaperButtonStyle = PaperButtonStyle.Primary,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: ImageVector? = null,
    compact: Boolean = false,
) {
    val palette = LocalPaperPalette.current
    val (container, content, border) = when (style) {
        PaperButtonStyle.Primary -> Triple(palette.action, palette.onAction, null)
        PaperButtonStyle.Secondary -> Triple(Color.Transparent, palette.ink, BorderStroke(1.5.dp, palette.ink))
        PaperButtonStyle.Tonal -> Triple(palette.sunken, palette.ink, null)
        PaperButtonStyle.Destructive -> Triple(palette.accentRed, palette.onAccentRed, null)
        PaperButtonStyle.Text -> Triple(Color.Transparent, palette.ink, null)
    }
    val interactive = enabled && !loading
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.96f)
    val disabledFilled = !enabled && !loading &&
        (style == PaperButtonStyle.Primary || style == PaperButtonStyle.Destructive)
    val containerAlpha = when {
        loading -> 0.72f
        enabled -> 1f
        else -> 0.38f
    }
    val effectiveContainer = if (disabledFilled) {
        palette.sunken
    } else {
        container.copy(alpha = container.alpha * containerAlpha)
    }
    val effectiveContent = when {
        disabledFilled -> palette.inkFaint
        enabled || loading -> content
        else -> content.copy(alpha = 0.38f)
    }
    val shownContainer by animatePaperColorAsState(effectiveContainer, tween(BitchatMotion.STANDARD_MS), "buttonContainer")
    val shownContent by animatePaperColorAsState(effectiveContent, tween(BitchatMotion.STANDARD_MS), "buttonContent")
    val shownBorder by animatePaperColorAsState(
        if (border != null) palette.ink.copy(alpha = containerAlpha) else Color.Transparent,
        tween(BitchatMotion.STANDARD_MS),
        "buttonBorder",
    )
    Row(
        modifier = modifier
            .then(if (compact) Modifier.minimumInteractiveComponentSize() else Modifier)
            .scale(scale)
            .heightIn(min = if (compact) 36.dp else 48.dp)
            .clip(PaperShapes.Pill)
            .background(shownContainer, PaperShapes.Pill)
            .then(
                if (border != null) Modifier.border(border.width, shownBorder, PaperShapes.Pill) else Modifier
            )
            .semantics { if (!interactive) disabled() }
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = interactive,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = if (compact) 14.dp else 22.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        PaperSwap(ButtonGlyph(loading, leadingIcon.takeUnless { loading }), alignment = Alignment.Center) { glyph ->
            Row {
                if (glyph.isSpinner) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(if (compact) 14.dp else 16.dp),
                        color = shownContent,
                        trackColor = Color.Transparent,
                        strokeWidth = 2.dp,
                        strokeCap = StrokeCap.Round,
                    )
                } else if (glyph.icon != null) {
                    Icon(
                        glyph.icon,
                        contentDescription = null,
                        tint = shownContent,
                        modifier = Modifier.size(if (compact) 16.dp else 18.dp),
                    )
                }
                if (glyph.isSpinner || glyph.icon != null) Spacer(Modifier.width(8.dp))
            }
        }
        PaperSwap(text, alignment = Alignment.Center) { shown ->
            Text(
                text = shown,
                style = if (compact) {
                    MaterialTheme.typography.labelMedium.copy(fontWeight = MaterialTheme.typography.labelLarge.fontWeight)
                } else {
                    MaterialTheme.typography.labelLarge
                },
                color = shownContent,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** What stands before the label of a [PaperButton]. */
private data class ButtonGlyph(val isSpinner: Boolean, val icon: ImageVector?)

/**
 * A round icon button: a visual disc of [size] centered inside a minimum 48dp touch target.
 *
 * By default a paper circle lifted off the page; pass [filled] for the solid ink variant, or [flat]
 * for a bare glyph. Inside a card or a composer a button is flat: the surface it sits on is already
 * the container, and a disc there would be a shape within a shape.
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
    flat: Boolean = false,
    enabled: Boolean = true,
    tint: Color? = null,
    container: Color? = null,
    enforceMinTouchTarget: Boolean = true,
) {
    val palette = LocalPaperPalette.current
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    val bg by animatePaperColorAsState(
        container ?: when {
            flat -> Color.Transparent
            filled -> palette.action
            else -> palette.card
        },
        tween(BitchatMotion.STANDARD_MS),
        "iconButtonDisc",
    )
    val glyphColor = tint ?: if (filled) palette.onAction else palette.ink
    val fg by animatePaperColorAsState(
        if (enabled) glyphColor else glyphColor.copy(alpha = 0.38f),
        tween(BitchatMotion.STANDARD_MS),
        "iconButtonGlyph",
    )
    Box(
        modifier = modifier
            .then(if (enforceMinTouchTarget) Modifier.minimumInteractiveComponentSize() else Modifier)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .scale(scale)
                .size(size)
                .then(
                    if (elevated && !filled && !flat) {
                        Modifier.paperSurface(palette, CircleShape, bg, PaperElevation.Raised)
                    } else {
                        Modifier.clip(CircleShape).background(bg, CircleShape)
                    },
                )
                .indication(interaction, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            PaperSwap(icon to contentDescription, contentKey = { it.first }) { (shown, description) ->
                Icon(
                    imageVector = shown,
                    contentDescription = description,
                    tint = fg,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

/**
 * The actions at the end of a header, joined on one raised pill as high as a [PaperIconButton].
 * Every action keeps a target of 48 or more, side by side without a line between them. With one
 * action it is the same round disc as every other header button.
 */
@Composable
fun PaperIsland(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Box(modifier = modifier.height(IslandTarget)) {
        // Behind the actions and smaller than their targets, as the disc of a [PaperIconButton] is.
        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(IslandInset)
                .paperSurface(LocalPaperPalette.current, CircleShape),
        )
        Row(verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/** A single glyph on a [PaperIsland]. [active] puts it on a disc of ink, for a mode that is on. */
@Composable
fun PaperIslandAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    PaperIconButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier.size(IslandTarget),
        size = 32.dp,
        filled = active,
        flat = !active,
    )
}

/** Height of a [PaperIsland] with its targets, and the least width of an action on it. */
val IslandTarget = 48.dp

/** How far the targets of a [PaperIsland] reach past its pill. */
private val IslandInset = 4.dp
