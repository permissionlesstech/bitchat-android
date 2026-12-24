package com.bitchat.android.core.ui.component.paper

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
import androidx.compose.foundation.layout.Spacer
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
    Row(
        modifier = modifier
            .then(if (compact) Modifier.minimumInteractiveComponentSize() else Modifier)
            .scale(scale)
            .heightIn(min = if (compact) 36.dp else 48.dp)
            .clip(PaperShapes.Pill)
            .background(effectiveContainer, PaperShapes.Pill)
            .then(
                if (border != null) {
                    Modifier.border(border.width, palette.ink.copy(alpha = containerAlpha), PaperShapes.Pill)
                } else {
                    Modifier
                },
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
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(if (compact) 14.dp else 16.dp),
                color = effectiveContent,
                trackColor = Color.Transparent,
                strokeWidth = 2.dp,
                strokeCap = StrokeCap.Round,
            )
            Spacer(Modifier.width(8.dp))
        } else if (leadingIcon != null) {
            Icon(
                leadingIcon,
                contentDescription = null,
                tint = effectiveContent,
                modifier = Modifier.size(if (compact) 16.dp else 18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = if (compact) {
                MaterialTheme.typography.labelMedium.copy(fontWeight = MaterialTheme.typography.labelLarge.fontWeight)
            } else {
                MaterialTheme.typography.labelLarge
            },
            color = effectiveContent,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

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
    val bg = container ?: when {
        flat -> Color.Transparent
        filled -> palette.action
        else -> palette.card
    }
    val fg = tint ?: if (filled) palette.onAction else palette.ink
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
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) fg else fg.copy(alpha = 0.38f),
                modifier = Modifier.size(iconSize),
            )
        }
    }
}
