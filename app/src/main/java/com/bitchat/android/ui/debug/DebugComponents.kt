package com.bitchat.android.ui.debug

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.ArrangedItems
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperCardSlice
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSlider
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlin.math.roundToInt

/** Section label with an optional action, e.g. `Clear`, on the right. */
@Composable
internal fun DebugSectionHeader(
    label: String,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: () -> Unit = {}
) {
    PaperSectionHeader(
        text = label,
        modifier = Modifier.padding(
            start = PaperSpacing.Screen,
            end = PaperSpacing.Screen,
            top = PaperSpacing.Group
        ),
        trailing = actionLabel?.let {
            { DebugTextAction(text = it, onClick = onAction, enabled = actionEnabled) }
        }
    )
}

/** A quiet text action: ink that opens or does something, red when it takes something away. */
@Composable
internal fun DebugTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = LocalPaperPalette.current.link
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = if (enabled) color else LocalPaperPalette.current.inkFaint.copy(alpha = 0.6f),
        maxLines = 1,
        modifier = modifier
            .pressScaleClickable(
                onClick = onClick,
                enabled = enabled,
                onClickLabel = text,
                pressedScale = 0.92f
            )
            .padding(horizontal = 6.dp, vertical = 8.dp)
    )
}

/** The grouped card every debug section sits in; same surface as the Settings tab. */
@Composable
internal fun DebugCard(content: @Composable ColumnScope.() -> Unit) {
    PaperCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen),
        content = content
    )
}

/**
 * One card made of lazy rows, so a list of a few hundred lines only composes what is visible.
 * Shows [emptyText] in the same card while there is nothing to list. [arranged] is for [itemMotion].
 */
internal fun <T : Any> LazyListScope.debugCardItems(
    keyPrefix: String,
    items: List<T>,
    key: (T) -> Any,
    emptyText: String,
    arranged: ArrangedItems<*>,
    row: @Composable LazyItemScope.(index: Int, item: T) -> Unit
) {
    if (items.isEmpty()) {
        item(key = "$keyPrefix:empty") {
            Box(itemMotion(arranged)) {
                DebugCard { DebugCaption(emptyText, Modifier.padding(PaperSpacing.Card)) }
            }
        }
        return
    }
    itemsIndexed(items, key = { _, item -> "$keyPrefix:${key(item)}" }) { index, item ->
        PaperCardSlice(
            isFirst = index == 0,
            isLast = index == items.lastIndex,
            modifier = itemMotion(arranged)
        ) {
            Column(Modifier.fillMaxWidth()) { row(index, item) }
        }
    }
}

/** Secondary text: hints, summaries and empty states. */
@Composable
internal fun DebugCaption(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalPaperPalette.current.inkMuted,
    textAlign: TextAlign? = null
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        textAlign = textAlign,
        modifier = modifier
    )
}

/** A machine value: counts, rates, IDs, addresses. */
@Composable
internal fun DebugMono(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalPaperPalette.current.inkMuted,
    textAlign: TextAlign? = null
) {
    Text(
        text = text,
        style = PaperType.monoValue,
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
        color = LocalPaperPalette.current.inkFaint,
        modifier = Modifier.padding(
            start = PaperSpacing.Screen + 6.dp,
            end = PaperSpacing.Screen + 6.dp,
            top = 8.dp
        )
    )
}

/** Label on the left, machine value on the right. */
@Composable
internal fun DebugValueRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = LocalPaperPalette.current.inkMuted
        )
        DebugMono(
            text = value,
            color = LocalPaperPalette.current.ink,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

/** Dividers between [DebugDeviceRow]s start under the text, after the dot. */
internal val DebugDeviceDividerInset = PaperSpacing.Card + 10.dp + 14.dp

/** A radio neighbour: colored dot, who it is, how it is linked, and one action. */
@Composable
internal fun DebugDeviceRow(
    dotColor: Color,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    actionColor: Color = LocalPaperPalette.current.link,
    onAction: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = PaperSpacing.Card, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperDot(color = dotColor, size = 10.dp)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = LocalPaperPalette.current.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            DebugMono(subtitle, Modifier.easedTextHeight())
        }
        if (actionLabel != null) {
            DebugTextAction(
                text = actionLabel,
                onClick = onAction,
                color = actionColor,
                modifier = Modifier.padding(vertical = 6.dp)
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
    val palette = LocalPaperPalette.current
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
    // Set from elsewhere the thumb glides to its value. Under the finger it is where the finger is.
    val eased by animateFloatAsState(
        targetValue = shown.toFloat(),
        animationSpec = if (draft != null) snap() else tween(BitchatMotion.STANDARD_MS),
        label = "debugSlider"
    )
    val labelText = label(shown)
    val trailing = valueText?.invoke(shown)

    Column(modifier = Modifier.padding(start = PaperSpacing.Card, end = PaperSpacing.Card, top = 14.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = labelText,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.ink,
                modifier = Modifier.weight(1f)
            )
            if (trailing != null) DebugMono(trailing)
        }
        PaperSlider(
            value = draft?.toFloat() ?: eased,
            onValueChange = { draft = snapToStep(it, range, step) },
            onValueChangeFinished = {
                draft?.takeIf { it != value }?.let(onCommit)
                draft = null
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            interactionSource = interactionSource,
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
