package com.bitchat.android.ui.reactions

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ReactionSummary

@Composable
fun rememberReactionPickerState(): ReactionPickerState = remember { ReactionPickerState() }

/**
 * The message whose reaction picker is open, and the finger that opened it.
 *
 * The picker works in two ways from the same long press. While the finger is still down
 * ([isHolding]), sliding to an emoji and letting go reacts in one motion. Lifting without reaching
 * an emoji leaves the picker open to be tapped.
 */
@Stable
class ReactionPickerState {
    var target by mutableStateOf<BitchatMessage?>(null)
        private set

    /** Whether the open message sits at the end side, as own bubbles do. */
    internal var alignEnd by mutableStateOf(false)
        private set

    /** The open message's row, in root coordinates. Kept after closing for the exit animation. */
    internal var rowBounds by mutableStateOf<Rect?>(null)

    /** The part of the message list not covered by a header or composer, in root coordinates. */
    internal var viewport by mutableStateOf<Rect?>(null)

    /** How far the list should move up to make room for the menu, and how far it has by now. */
    internal var lift by mutableFloatStateOf(0f)
    internal var appliedLift = 0f

    /** Reactions of the conversation on screen, published by the message list. */
    internal var summary by mutableStateOf(ReactionSummary.EMPTY)

    internal var isHolding by mutableStateOf(false)
        private set

    /** Slot holding the finger, or -1. Survives closing, so the chosen emoji leaves highlighted. */
    internal var hovered by mutableIntStateOf(NONE)
        private set

    internal var finger by mutableStateOf(Offset.Zero)
        private set

    internal var slots: ReactionSlots? = null
    internal var onSlotChosen: (Int) -> Unit = {}
    internal var listCoordinates: LayoutCoordinates? = null

    private var pointerDownAt: Offset? = null
    private var hasTravelled = false
    private var hasHovered = false

    fun open(message: BitchatMessage, alignEnd: Boolean) {
        this.alignEnd = alignEnd
        slots = null
        rowBounds = null
        lift = 0f
        hovered = NONE
        hasTravelled = false
        hasHovered = false
        // Accessibility services open the picker without a finger on the screen.
        isHolding = pointerDownAt != null
        pointerDownAt?.let { finger = it }
        target = message
    }

    /** Keeps the open message current as the conversation changes, or closes if it is gone. */
    internal fun refresh(messages: List<BitchatMessage>) {
        val open = target ?: return
        val latest = messages.lastOrNull { it.id == open.id }
        if (latest == null) dismiss() else target = latest
    }

    fun dismiss() {
        isHolding = false
        target = null
    }

    internal fun onPointerDown(position: Offset) {
        pointerDownAt = position
    }

    internal fun onPointerGone() {
        pointerDownAt = null
        if (isHolding) {
            isHolding = false
            hovered = NONE
        }
    }

    internal fun onHoldMove(position: Offset, metrics: SnapMetrics, deadZone: Float) {
        finger = position
        // The bar can open within reach of a finger that has not moved; that is not a choice yet.
        if (!hasTravelled) {
            val start = pointerDownAt ?: position
            hasTravelled = (position - start).getDistance() > deadZone
        }
        val current = slots
        if (!hasTravelled || current == null) return
        hovered = snapToReaction(position, current, hovered, metrics)
        if (hovered != NONE) hasHovered = true
    }

    internal fun onHoldRelease() {
        isHolding = false
        when {
            hovered != NONE -> onSlotChosen(hovered)
            // Reaching the emoji and backing out again is a change of mind.
            hasHovered -> dismiss()
        }
    }

    private companion object {
        const val NONE = -1
    }
}

/**
 * Follows the finger that opened the picker, wherever it goes.
 *
 * The finger went down on a message, so the message list keeps receiving it even though the picker
 * is drawn on top. Listening in the initial pass and consuming keeps the list from scrolling.
 */
internal fun Modifier.trackReactionHold(state: ReactionPickerState): Modifier = onPlaced {
    state.listCoordinates = it
}.pointerInput(state) {
    fun toRoot(position: Offset): Offset =
        state.listCoordinates?.takeIf { it.isAttached }?.localToRoot(position) ?: position

    val metrics = SnapMetrics(
        captureDistance = 20.dp.toPx(),
        releaseDistance = 56.dp.toPx(),
        switchResistance = 10.dp.toPx(),
    )
    val deadZone = 12.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        state.onPointerDown(toRoot(down.position))
        try {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial)
                    .changes
                    .firstOrNull { it.id == down.id }
                    ?: break
                // The system taking the gesture away arrives as an already consumed release.
                val isCancelled = !change.pressed && change.isConsumed
                if (state.isHolding && !isCancelled) {
                    state.onHoldMove(toRoot(change.position), metrics, deadZone)
                    change.consume()
                    if (!change.pressed) state.onHoldRelease()
                }
                if (!change.pressed) break
            }
        } finally {
            state.onPointerGone()
        }
    }
}
