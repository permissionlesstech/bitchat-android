package com.bitchat.android.ui.message

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.riseWithList
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.ui.reactions.ReactionPickerState
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.replies.ReplyPreviewLabels
import com.bitchat.android.ui.replies.ShownQuote
import com.bitchat.android.ui.replies.SwipeToReply
import com.bitchat.android.ui.theme.LocalPaperPalette

/** How a message sits between its neighbours. */
internal class TranscriptPlace(
    val showsDay: Boolean,
    val isGrouped: Boolean,
    val endsRun: Boolean,
    val topSpacing: Dp,
    /** The message after it, or null for the newest. */
    val next: BitchatMessage?,
)

/**
 * reverseLayout renders index 0 at the bottom, so the chronological predecessor of a row lives at
 * a *higher* original index offset. Resolved against the original list rather than the reversed
 * view to keep the grouping logic readable.
 */
internal fun placeInTranscript(messages: List<BitchatMessage>, reversedIndex: Int): TranscriptPlace {
    val originalIndex = messages.lastIndex - reversedIndex
    val message = messages[originalIndex]
    val previous = messages.getOrNull(originalIndex - 1)
    val next = messages.getOrNull(originalIndex + 1)
    val newDay = startsNewDay(previous, message)
    // A day break always starts a new run, so the name shows again under the divider.
    val isGrouped = !newDay && MessageGrouping.shouldGroup(previous, message)
    return TranscriptPlace(
        showsDay = needsDayDivider(previous, message, System.currentTimeMillis()),
        isGrouped = isGrouped,
        endsRun = next == null || startsNewDay(message, next) ||
            !MessageGrouping.shouldGroup(message, next),
        topSpacing = MessageGrouping.topSpacingFor(
            isGrouped = isGrouped,
            // The rule of a new day brings its own room.
            isFirstInList = originalIndex == 0 || newDay,
        ),
        next = next,
    )
}

/** Only replies pay for the search, and only while their row is composed. */
@Composable
internal fun rememberShownQuote(
    message: BitchatMessage,
    messages: List<BitchatMessage>,
    replyLabels: ReplyPreviewLabels,
): ShownQuote? = remember(message.id, message.content, messages, replyLabels) {
    if (message.type != BitchatMessageType.Message) null
    else MessageReplyCodec.parse(message.content)?.let { quote ->
        ShownQuote(quote, QuotedReplies.findQuoted(messages, message, quote, replyLabels))
    }
}

/**
 * What happens around a message in the list: the day divider above it, its movement when messages
 * come and go, the drag that replies to it, and the light on it when a quote led here.
 */
@Composable
internal fun LazyItemScope.TranscriptRow(
    message: BitchatMessage,
    /** See [MessageRowKeys]. */
    rowKey: String,
    place: TranscriptPlace,
    /** That of [place], or on its way there. */
    topSpacing: Dp,
    handsOnTime: Boolean,
    enteringIds: Set<String>,
    risesInPlace: Boolean,
    placementArmed: Boolean,
    listState: LazyListState,
    reactionPicker: ReactionPickerState?,
    quoteHighlight: QuoteHighlight,
    onReply: ((BitchatMessage) -> Unit)?,
    /** Draws the message itself. */
    content: @Composable (rowModifier: Modifier) -> Unit,
) {
    val highlightColor = LocalPaperPalette.current.link
    val rowModifier = Modifier
        .reportsPickedRow(reactionPicker, message.id, topSpacing)
        .then(
            if (quoteHighlight.messageID == message.id) {
                Modifier.litUp(quoteHighlight, highlightColor, topSpacing)
            } else {
                Modifier
            }
        )
    Column(
        modifier = Modifier
            // Animates the shift when a neighbour is inserted or removed: this is what
            // makes the conversation glide up instead of jumping.
            .animateItem(
                // Entry fade is handled by risesFromComposer, together with the slide, so the
                // two cannot drift out of step.
                fadeInSpec = null,
                placementSpec = if (placementArmed) MessagePlacementSpec else null,
                fadeOutSpec = MessageFadeOutSpec
            )
            .riseWithList(enabled = handsOnTime, spec = MessageEntrySpec)
            .risesFromComposer(message.id, rowKey, enteringIds, risesInPlace && placementArmed, listState)
    ) {
        AnimatedRowSlot(if (place.showsDay) ({ PaperDayDivider(date = message.timestamp) }) else null)
        SwipeToReply(
            enabled = onReply != null && QuotedReplies.canReply(message),
            onReply = { onReply?.invoke(message) }
        ) {
            content(rowModifier)
        }
    }
}

/**
 * Slides an arriving message in from behind the composer.
 *
 * Decided once per item instance, so an item recycling back into view during a scroll never
 * re-animates. Items that are not arriving skip the animation machinery entirely: no Animatable,
 * no coroutine, and no extra render layer per row.
 */
@Composable
private fun Modifier.risesFromComposer(
    messageID: String,
    rowKey: String,
    enteringIds: Set<String>,
    arrivalsRise: Boolean,
    listState: LazyListState,
): Modifier {
    val arrivedWith = remember(rowKey) {
        enteringIds.takeIf { arrivalsRise && messageID in it }
    }
    if (arrivedWith == null) return this
    val entry = remember(rowKey) { Animatable(0f) }
    LaunchedEffect(rowKey) { entry.animateTo(1f, MessageEntrySpec) }
    // A draw-time transform only: no measure, no layout, and no recomposition of the
    // message content on any frame of the animation.
    return graphicsLayer {
        val progress = entry.value
        if (progress < 1f) {
            // Everything that arrived together starts below the edge as one block.
            val block = listState.layoutInfo.visibleItemsInfo.sumOf { item ->
                if (item.key in arrivedWith) item.size else 0
            }
            alpha = (progress / ArrivalOpaqueAt).coerceIn(0f, 1f)
            translationY = (1f - progress) * block
        }
    }
}

/** The light a quote leaves on the message it led to. */
private fun Modifier.litUp(highlight: QuoteHighlight, color: Color, topSpacing: Dp): Modifier = drawBehind {
    val top = topSpacing.toPx() / 2
    drawRoundRect(
        color = color.copy(alpha = highlight.alpha),
        topLeft = Offset(-8.dp.toPx(), top),
        size = Size(size.width + 16.dp.toPx(), size.height - top),
        cornerRadius = CornerRadius(10.dp.toPx())
    )
}
