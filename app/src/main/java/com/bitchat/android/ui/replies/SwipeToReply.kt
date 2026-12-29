package com.bitchat.android.ui.replies

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** How far a message has to be pulled for letting go to start a reply. */
private val ReplyThreshold = 56.dp

/** Past the threshold the message follows the finger only this much, so the end is felt. */
private const val PULL_RESISTANCE = 0.22f

/** A pull has to be this much more sideways than up or down, or the conversation scrolls. */
private const val SIDEWAYS_RATIO = 1.5f

private val ReplyMarkSize = 34.dp

/** How far a message moves for a finger that has gone [pulled] towards a reply. */
internal fun replyPullOffset(pulled: Float, threshold: Float): Float = when {
    pulled <= 0f -> 0f
    pulled <= threshold -> pulled
    else -> threshold + (pulled - threshold) * PULL_RESISTANCE
}

/** Whether a movement with this [travel] so far pulls a message towards a reply. */
internal fun startsReplyPull(travel: Offset, towardsReply: Float, touchSlop: Float): Boolean =
    travel.x * towardsReply > touchSlop && abs(travel.x) > abs(travel.y) * SIDEWAYS_RATIO

/** One message's pull. [offset] is a distance: which way it goes depends on the language. */
@Stable
private class ReplyPull(private val scope: CoroutineScope) {
    var offset by mutableFloatStateOf(0f)
        private set
    private var settling: Job? = null

    fun moveTo(value: Float) {
        settling?.cancel()
        offset = value
    }

    /** Springs back to rest, from wherever the finger let go. */
    fun release() {
        settling?.cancel()
        settling = scope.launch {
            Animatable(offset).animateTo(
                0f,
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
            ) { offset = value }
        }
    }
}

/**
 * Dragging a message to the left replies to it, wherever in its row the finger goes down. A knock
 * says that letting go now starts the reply; going back before that calls it off. Right-to-left
 * languages mirror it.
 *
 * The long-press menu has the same Reply, for people who cannot or do not want to drag.
 */
@Composable
internal fun SwipeToReply(
    enabled: Boolean,
    onReply: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }
    val scope = rememberCoroutineScope()
    val pull = remember(scope) { ReplyPull(scope) }
    val haptic = LocalHapticFeedback.current
    val currentOnReply by rememberUpdatedState(onReply)
    val towardsReply = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f

    Box(
        modifier.pointerInput(towardsReply, haptic) {
            val threshold = ReplyThreshold.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val start = awaitReplyPull(down.id, towardsReply) ?: return@awaitEachGesture
                var pulled = (start.position.x - down.position.x) * towardsReply - viewConfiguration.touchSlop
                var isArmed = false
                var isReleased = false
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        // The system taking the gesture away arrives as an already consumed release.
                        if (change.isConsumed) break
                        pulled += change.positionChange().x * towardsReply
                        pull.moveTo(replyPullOffset(pulled, threshold))
                        if (!isArmed && pulled >= threshold) {
                            isArmed = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        } else if (isArmed && pulled < threshold) {
                            isArmed = false
                        }
                        change.consume()
                        if (!change.pressed) {
                            isReleased = true
                            break
                        }
                    }
                } finally {
                    pull.release()
                }
                if (isReleased && isArmed) currentOnReply()
            }
        }
    ) {
        val isPulled by remember(pull) { derivedStateOf { pull.offset > 0f } }
        if (isPulled) ReplyMark(pull, Modifier.align(Alignment.CenterEnd))
        Box(Modifier.graphicsLayer { translationX = pull.offset * towardsReply }) { content() }
    }
}

/**
 * Waits until the finger has clearly set off towards a reply, and returns that movement. Null once
 * it is lifted, goes another way, or belongs to something else: a scroll, or the held message menu.
 */
private suspend fun AwaitPointerEventScope.awaitReplyPull(
    pointer: PointerId,
    towardsReply: Float
): PointerInputChange? {
    val touchSlop = viewConfiguration.touchSlop
    var travel = Offset.Zero
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == pointer } ?: return null
        if (!change.pressed || change.isConsumed) return null
        travel += change.positionChange()
        if (startsReplyPull(travel, towardsReply, touchSlop)) {
            change.consume()
            return change
        }
        if (travel.x * towardsReply < -touchSlop || abs(travel.y) > touchSlop) return null
    }
}

/** The arrow behind the message, growing with the pull and inked once letting go replies. */
@Composable
private fun ReplyMark(pull: ReplyPull, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val threshold = with(LocalDensity.current) { ReplyThreshold.toPx() }
    val isArmed by remember(pull, threshold) { derivedStateOf { pull.offset >= threshold } }
    Box(
        modifier = modifier
            .size(ReplyMarkSize)
            .graphicsLayer {
                val progress = (pull.offset / threshold).coerceIn(0f, 1f)
                alpha = progress
                scaleX = 0.5f + 0.5f * progress
                scaleY = 0.5f + 0.5f * progress
            }
            .background(if (isArmed) palette.ink else palette.sunken, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = PaperIcons.Reply,
            contentDescription = null,
            tint = if (isArmed) palette.paper else palette.inkMuted,
            modifier = Modifier.size(17.dp)
        )
    }
}
