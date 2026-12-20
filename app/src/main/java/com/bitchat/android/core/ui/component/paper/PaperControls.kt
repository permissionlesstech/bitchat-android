package com.bitchat.android.core.ui.component.paper

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
    val bg by animateColorAsState(
        if (selected) palette.ink else palette.card,
        tween(BitchatMotion.STANDARD_MS),
        label = "chipBg",
    )
    val fg by animateColorAsState(
        if (selected) palette.onInk else palette.ink,
        tween(BitchatMotion.STANDARD_MS),
        label = "chipFg",
    )
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .height(34.dp)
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
 * For two to four short options (theme, transcript style, scopes).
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
    // In dark mode `sunken` is lighter than `card`, so a `card` thumb would look recessed.
    // Use a recessed dark track with a hairline outline and a distinctly lifted thumb instead.
    val trackColor = if (palette.isDark) Color(0xFF171614) else palette.sunken
    val selectedColor = if (palette.isDark) Color(0xFF34312D) else palette.card
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .background(trackColor, PaperShapes.Pill)
            .then(
                if (palette.isDark) Modifier.border(1.dp, palette.hairline, PaperShapes.Pill) else Modifier
            )
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val contentColor by animateColorAsState(
                targetValue = if (isSelected) palette.ink else palette.inkMuted,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                label = "segmentedLabel",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .then(
                        if (isSelected) {
                            Modifier.paperSurface(palette, PaperShapes.Pill, selectedColor, PaperElevation.Raised)
                        } else {
                            Modifier.clip(PaperShapes.Pill)
                        },
                    )
                    .selectable(
                        selected = isSelected,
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
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
        }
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
    val palette = LocalPaperPalette.current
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
    val palette = LocalPaperPalette.current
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

/** Thin ink progress bar, for sends and downloads. Pass null [fraction] for indeterminate motion. */
@Composable
fun PaperProgressBar(
    fraction: Float? = null,
    modifier: Modifier = Modifier,
    color: Color? = null,
) {
    val palette = LocalPaperPalette.current
    val fill = color ?: palette.ink
    if (fraction == null) {
        LinearProgressIndicator(
            modifier = modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(PaperShapes.Pill),
            color = fill,
            trackColor = palette.sunken,
            strokeCap = StrokeCap.Round,
        )
        return
    }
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
                .background(fill, PaperShapes.Pill),
        )
    }
}
