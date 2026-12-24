package com.bitchat.android.ui.chat

import androidx.compose.animation.fadeOut
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.BitchatMotion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.compose.runtime.remember
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/**
 * Height of the soft fade under a floating conversation header.
 *
 * The header itself is solid paper, so nothing ghosts through behind its title. Below it the
 * transcript dissolves over this short ramp instead of being cut off at a hard edge, the same way
 * it fades out above the floating composer.
 */
internal val ConversationHeaderFadeHeight: Dp = 14.dp

/** Soft gradient skirt placed directly below a floating conversation header. */
@Composable
internal fun ConversationHeaderFade(modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(ConversationHeaderFadeHeight)
            .background(
                Brush.verticalGradient(
                    0f to bg,
                    1f to bg.copy(alpha = 0f),
                )
            )
    )
}

/**
 * Whether there is anything to read. Reactions travel as messages of their own and are drawn on
 * the message they answer, so one whose message is gone leaves the conversation empty.
 */
internal fun List<BitchatMessage>.hasVisibleMessages(): Boolean =
    any { !MessageReactionCodec.isReaction(it) }

/**
 * Fills a conversation nobody has written in yet with who or what it is, and one line. It waits a
 * moment, so it never flashes up while the history is still being read. Another [title] fades in
 * over the last one, which goes on showing the [leading] and [action] it came with: pass others for
 * it, rather than the same ones that draw something else.
 */
@Composable
internal fun EmptyConversation(
    title: String,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    isVisible: Boolean = true,
    /** What to do next. */
    text: String? = null,
    action: (@Composable () -> Unit)? = null,
    leading: @Composable () -> Unit
) {
    val palette = LocalPaperPalette.current
    val visibility = remember { MutableTransitionState(false) }.apply { targetState = isVisible }
    AnimatedVisibility(
        visibleState = visibility,
        enter = fadeIn(tween(BitchatMotion.EMPHASIZED_MS, delayMillis = EMPTY_DELAY_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
        // Over the empty list, which would take the touches and hide all of it from TalkBack.
        modifier = modifier.fillMaxSize().zIndex(1f)
    ) {
        // Each fills the page, so both stand still in its middle, however tall they are.
        PaperSwap(EmptyMessage(title, text, action, leading), contentKey = { it.title }) { shown ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
            ) {
                shown.leading()
                // Set like every empty page: a heading in ink, and anything more under it, muted.
                Text(
                    text = shown.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.ink,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (shown.text != null) {
                    Text(
                        text = shown.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted,
                        textAlign = TextAlign.Center
                    )
                }
                shown.action?.invoke()
            }
        }
    }
}

private data class EmptyMessage(
    val title: String,
    val text: String?,
    val action: (@Composable () -> Unit)?,
    val leading: @Composable () -> Unit
)

private const val EMPTY_DELAY_MS = 300

/** Least height the composer may use, whatever the header takes. */
private val MinComposerRoom: Dp = 160.dp

private enum class ConversationSlot { Composer, Messages, ScrollToBottom }

/**
 * Conversation body layout shared by main chat and private chats.
 *
 * Uses [SubcomposeLayout] so the floating composer is measured first and its exact height is passed
 * to [messages] via [PaddingValues] in the same layout pass—no 1-frame padding jump and no
 * snapshot state mutation during measurement.
 */
@Composable
internal fun ConversationScaffold(
    topContentPadding: Dp,
    composer: @Composable () -> Unit,
    messages: @Composable (contentPadding: PaddingValues) -> Unit,
    modifier: Modifier = Modifier,
    scrollToBottom: (@Composable () -> Unit)? = null,
) {
    SubcomposeLayout(modifier = modifier) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val width = constraints.maxWidth
        val height = constraints.maxHeight

        // The composer never grows under the header: its suggestion lists shrink instead. On a very
        // short window it still gets enough room for the field itself.
        val composerMax = (height - topContentPadding.roundToPx())
            .coerceAtLeast(minOf(height, MinComposerRoom.roundToPx()))
        val composerPlaceables = subcompose(ConversationSlot.Composer, composer)
            .map { it.measure(loose.copy(maxHeight = composerMax)) }
        val composerHeight = composerPlaceables.maxOfOrNull { it.height } ?: 0

        val contentPadding = PaddingValues(
            top = topContentPadding,
            bottom = composerHeight.toDp(),
        )
        val messagePlaceables = subcompose(ConversationSlot.Messages) {
            // One layer, whatever the order inside, so that the composer stays above all of it.
            Box(propagateMinConstraints = true) { messages(contentPadding) }
        }.map { it.measure(constraints) }

        val fabPlaceables = if (scrollToBottom != null) {
            subcompose(ConversationSlot.ScrollToBottom, scrollToBottom).map { it.measure(loose) }
        } else {
            emptyList()
        }
        val fabMarginEnd = 16.dp.roundToPx()
        val fabMarginBottom = 8.dp.roundToPx()

        layout(width, height) {
            messagePlaceables.forEach { it.place(0, 0) }
            composerPlaceables.forEach { it.place((width - it.width) / 2, height - it.height) }
            fabPlaceables.forEach { fab ->
                val x = (width - fab.width - fabMarginEnd).coerceAtLeast(0)
                val y = (height - composerHeight - fab.height - fabMarginBottom).coerceAtLeast(0)
                fab.placeRelative(x, y)
            }
        }
    }
}
