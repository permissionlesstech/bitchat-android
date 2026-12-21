package com.bitchat.android.ui.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.AboutCardShape
import com.bitchat.android.ui.AboutHorizontalPadding
import com.bitchat.android.ui.AboutSectionLabel
import com.bitchat.android.ui.SheetRowHorizontal
import com.bitchat.android.ui.SheetRowVertical
import com.bitchat.android.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import kotlin.math.roundToInt

/** Uppercase section label with an optional action, e.g. `CLEAR`, on the right. */
@Composable
internal fun DebugSectionHeader(
    label: String,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: () -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom
    ) {
        AboutSectionLabel(text = label, modifier = Modifier.weight(1f))
        if (actionLabel != null) {
            Text(
                text = actionLabel.uppercase(),
                fontFamily = BitchatFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.8.sp,
                color = if (actionEnabled) colorScheme.primary else LocalBitchatPalette.current.textTertiary,
                modifier = Modifier
                    .pressScaleClickable(
                        onClick = onAction,
                        enabled = actionEnabled,
                        onClickLabel = actionLabel,
                        pressedScale = 0.92f
                    )
                    .padding(start = 16.dp, end = AboutHorizontalPadding, top = 24.dp, bottom = 8.dp)
            )
        }
    }
}

/** The grouped card every debug section sits in; same surface as the Settings tab. */
@Composable
internal fun DebugCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding),
        shape = AboutCardShape,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * One card made of lazy rows, so a list of a few hundred lines only composes what is visible.
 * Shows [emptyText] in the same card while there is nothing to list.
 */
internal fun <T : Any> LazyListScope.debugCardItems(
    keyPrefix: String,
    items: List<T>,
    key: (T) -> Any,
    emptyText: String,
    row: @Composable LazyItemScope.(index: Int, item: T) -> Unit
) {
    if (items.isEmpty()) {
        item(key = "$keyPrefix:empty") {
            DebugCard { DebugCaption(emptyText, Modifier.padding(SheetRowHorizontal)) }
        }
        return
    }
    itemsIndexed(items, key = { _, item -> "$keyPrefix:${key(item)}" }) { index, item ->
        val square = CornerSize(0.dp)
        val shape = AboutCardShape.copy(
            topStart = if (index == 0) AboutCardShape.topStart else square,
            topEnd = if (index == 0) AboutCardShape.topEnd else square,
            bottomStart = if (index == items.lastIndex) AboutCardShape.bottomStart else square,
            bottomEnd = if (index == items.lastIndex) AboutCardShape.bottomEnd else square
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AboutHorizontalPadding)
                .background(MaterialTheme.colorScheme.surface, shape)
        ) {
            row(index, item)
        }
    }
}

/** Secondary text: hints, summaries and empty states. */
@Composable
internal fun DebugCaption(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign: TextAlign? = null
) {
    Text(
        text = text,
        fontFamily = BitchatFontFamily,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = color,
        textAlign = textAlign,
        modifier = modifier
    )
}

/** Quiet explanation below a card. */
@Composable
internal fun DebugFootnote(text: String) {
    DebugCaption(
        text = text,
        color = LocalBitchatPalette.current.textTertiary,
        modifier = Modifier.padding(
            start = AboutHorizontalPadding + SheetRowHorizontal,
            end = AboutHorizontalPadding + SheetRowHorizontal,
            top = 8.dp
        )
    )
}

/** Label on the left, value on the right. */
@Composable
internal fun DebugValueRow(label: String, value: String) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = SheetRowHorizontal, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = label,
            fontFamily = BitchatFontFamily,
            fontSize = 13.sp,
            color = colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            fontFamily = BitchatFontFamily,
            fontSize = 13.sp,
            color = colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

/** A radio neighbour: colored dot, who it is, how it is linked, and one action. */
@Composable
internal fun DebugDeviceRow(
    dotColor: Color,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    actionColor: Color = MaterialTheme.colorScheme.primary,
    onAction: () -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = SheetRowHorizontal, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(dotColor, CircleShape)
        )
        Spacer(Modifier.width(14.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = SheetRowVertical),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                fontFamily = BitchatFontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            DebugCaption(subtitle)
        }
        if (actionLabel != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = actionLabel.uppercase(),
                fontFamily = BitchatFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.8.sp,
                color = actionColor,
                maxLines = 1,
                modifier = Modifier
                    .pressScaleClickable(onClick = onAction, onClickLabel = actionLabel, pressedScale = 0.92f)
                    .padding(horizontal = 4.dp, vertical = 16.dp)
            )
        }
    }
}

/**
 * Slider over whole numbers that applies the value once, when the finger lifts. [label] and
 * [valueText] follow the finger; a label that already contains the number needs no [valueText].
 *
 * Writing on every drag frame would store the preference dozens of times and, for the spam
 * limits, hand every sender a fresh budget each time.
 */
@Composable
internal fun DebugSlider(
    label: @Composable (Int) -> String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    valueText: ((Int) -> String)? = null,
    onCommit: (Int) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    var draft by remember(value) { mutableStateOf<Int?>(null) }
    LaunchedEffect(interactionSource) {
        var dragging = false
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> dragging = true
                is DragInteraction.Stop -> dragging = false
                is DragInteraction.Cancel -> {
                    dragging = false
                    draft = null
                }
                // Only clear on PressCancel when a drag did not take over the gesture.
                is PressInteraction.Cancel -> if (!dragging) draft = null
            }
        }
    }
    val shown = draft ?: value
    val labelText = label(shown)
    val trailing = valueText?.invoke(shown)

    Column(modifier = Modifier.padding(start = SheetRowHorizontal, end = SheetRowHorizontal, top = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                text = labelText,
                fontFamily = BitchatFontFamily,
                fontSize = 13.sp,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (trailing != null) {
                Text(
                    text = trailing,
                    fontFamily = BitchatFontFamily,
                    fontSize = 13.sp,
                    color = colorScheme.onSurfaceVariant
                )
            }
        }
        Slider(
            value = shown.toFloat(),
            onValueChange = { draft = snapToStep(it, range, step) },
            onValueChangeFinished = {
                draft?.takeIf { it != value }?.let(onCommit)
                draft = null
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            interactionSource = interactionSource,
            colors = SliderDefaults.colors(
                thumbColor = colorScheme.primary,
                activeTrackColor = colorScheme.primary,
                inactiveTrackColor = colorScheme.surfaceVariant
            ),
            modifier = Modifier.semantics {
                contentDescription = labelText
                stateDescription = trailing ?: shown.toString()
            }
        )
    }
}

/** Nearest multiple of [step] counted from the start of [range]. */
internal fun snapToStep(raw: Float, range: IntRange, step: Int): Int =
    (range.first + ((raw - range.first) / step).roundToInt() * step).coerceIn(range)
