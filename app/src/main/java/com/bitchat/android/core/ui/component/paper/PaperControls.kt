package com.bitchat.android.core.ui.component.paper

import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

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
    val palette = LocalPaperPalette.current
    val bg by animatePaperColorAsState(
        if (selected) palette.action else palette.card,
        tween(BitchatMotion.STANDARD_MS),
        label = "chipBg",
    )
    val fg by animatePaperColorAsState(
        if (selected) palette.onAction else palette.ink,
        tween(BitchatMotion.STANDARD_MS),
        label = "chipFg",
    )
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 34.dp)
            .paperSurface(
                palette,
                PaperShapes.Chip,
                bg,
                if (selected) PaperElevation.Flat else PaperElevation.Raised,
            )
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        }
        Text(text = text, style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 1)
    }
}

/**
 * A row of mutually exclusive options in one sunken track, the selected one lifted as a card.
 * For two to five short options (theme, transcript style, scopes). The card slides to the option
 * that is picked.
 */
@Composable
fun <T> PaperSegmented(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .background(palette.segmentedTrack, PaperShapes.Pill)
            .then(
                if (palette.useCardHairline) Modifier.border(1.dp, palette.hairline, PaperShapes.Pill) else Modifier
            )
            .padding(4.dp),
    ) {
        val gap = 4.dp
        val segmentWidth = (maxWidth - gap * (options.size - 1)) / options.size.coerceAtLeast(1)
        val selectedIndex = options.indexOf(selected)
        val thumbOffset by animateDpAsState(
            targetValue = (segmentWidth + gap) * selectedIndex.coerceAtLeast(0),
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            label = "segmentedThumb",
        )
        if (selectedIndex >= 0) {
            Box(Modifier.matchParentSize()) {
                Box(
                    Modifier
                        // Mirrored in right-to-left layouts, like the row of options.
                        .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                        .width(segmentWidth)
                        .fillMaxHeight()
                        .paperSurface(palette, PaperShapes.Pill, palette.segmentedThumb, PaperElevation.Raised)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            options.forEach { option ->
                val isSelected = option == selected
                val contentColor by animatePaperColorAsState(
                    targetValue = if (isSelected) palette.onSegmentedThumb else palette.inkMuted,
                    animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    label = "segmentedLabel",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clip(PaperShapes.Pill)
                        .selectable(
                            selected = isSelected,
                            // The sliding card is the feedback; a ripple would flash grey under it.
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { onSelect(option) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label(option),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // Centred, so this only counts where five options share a small screen.
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                }
            }
        }
    }
}

/**
 * Ink-on-ink switch: no colour for a setting that is merely on. Inside a tinted card it takes the
 * card's colour as [checkedColor] instead, with [onCheckedColor] for its knob.
 */
@Composable
fun PaperSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    checkedColor: Color = LocalPaperPalette.current.action,
    onCheckedColor: Color = LocalPaperPalette.current.onAction,
) {
    val palette = LocalPaperPalette.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = onCheckedColor,
            checkedTrackColor = checkedColor,
            checkedBorderColor = checkedColor,
            // Muted ink, so an off switch stays visible on dark paper too.
            uncheckedThumbColor = palette.inkMuted,
            uncheckedTrackColor = palette.sunken,
            uncheckedBorderColor = palette.inkMuted,
            disabledCheckedTrackColor = checkedColor.copy(alpha = 0.3f),
            disabledUncheckedTrackColor = palette.sunken.copy(alpha = 0.6f),
        ),
    )
}

/**
 * A thin ink track with a round thumb, in place of Material's bar handle and tick dots.
 * Snaps to [steps] exactly like the Material slider it wraps, so gestures and accessibility match.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaperSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val palette = LocalPaperPalette.current
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        interactionSource = interactionSource,
        thumb = {
            Box(
                Modifier
                    .size(24.dp)
                    .paperSurface(palette, PaperShapes.Pill, palette.action, PaperElevation.Raised)
                    .padding(7.dp)
                    .background(palette.onAction, PaperShapes.Pill),
            )
        },
        track = { state ->
            val span = state.valueRange.endInclusive - state.valueRange.start
            val fraction = if (span > 0f) (state.value - state.valueRange.start) / span else 0f
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .background(palette.inkFaint.copy(alpha = 0.35f), PaperShapes.Pill),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(palette.action, PaperShapes.Pill),
                )
            }
        },
    )
}

/** Colours for Material outlined text fields on paper: a white well with a hairline. */
@Composable
fun paperTextFieldColors(): TextFieldColors {
    val palette = LocalPaperPalette.current
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = palette.card,
        unfocusedContainerColor = palette.card,
        disabledContainerColor = palette.sunken,
        // As quiet as the message field's outline.
        focusedBorderColor = palette.action.copy(alpha = if (palette.isDark) 0.50f else 0.35f),
        unfocusedBorderColor = palette.hairline,
        cursorColor = palette.action,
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

/** Thin ink progress bar, for sends and downloads. Pass null [fraction] for indeterminate motion. */
@Composable
fun PaperProgressBar(
    fraction: Float? = null,
    modifier: Modifier = Modifier,
    color: Color? = null,
    trackColor: Color? = null,
) {
    val palette = LocalPaperPalette.current
    val fill = color ?: palette.action
    val track = trackColor ?: palette.sunken
    if (fraction == null) {
        LinearProgressIndicator(
            modifier = modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(PaperShapes.Pill),
            color = fill,
            trackColor = track,
            strokeCap = StrokeCap.Round,
        )
        return
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(PaperShapes.Pill)
            .background(track),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(3.dp)
                .background(fill, PaperShapes.Pill),
        )
    }
}
