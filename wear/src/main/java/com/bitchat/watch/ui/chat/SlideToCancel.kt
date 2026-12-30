package com.bitchat.watch.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.bitchat.watch.ui.WearHaptics

/**
 * Slide-to-cancel: while holding to record, the finger's position is tracked globally; the
 * overlay's mic button reports its bounds and becomes the cancel target when the finger hovers it
 * (with generous slack so the snap engages on approach).
 */
@Stable
internal class SlideToCancel {
    var cancelBounds by mutableStateOf<Rect?>(null)
    private var fingerPos by mutableStateOf(Offset.Zero)
    private var fingerActive by mutableStateOf(false)

    val isHovering: Boolean get() = fingerActive && isOnTarget(fingerPos)

    /** Returns whether the finger is on the cancel target now. */
    fun moveTo(position: Offset): Boolean {
        fingerPos = position
        fingerActive = true
        return isOnTarget(position)
    }

    fun lift() {
        fingerActive = false
    }

    /**
     * Magnetic attraction: as the finger approaches the target (but is not on it yet), the
     * button leans toward the finger and blushes red in proportion to the closeness;
     * only actually entering the activation zone snaps it into full cancel mode.
     */
    fun magnet(): CancelMagnet {
        val cancelCenter = cancelBounds?.center
        if (!fingerActive || cancelCenter == null) return CancelMagnet(proximity = 0f, pull = Offset.Zero)
        val toFinger = fingerPos - cancelCenter
        val dist = toFinger.getDistance()
        val proximity = ((MAGNET_OUTER_PX - dist) / (MAGNET_OUTER_PX - MAGNET_INNER_PX))
            .coerceIn(0f, 1f)
        return CancelMagnet(
            proximity = proximity,
            pull = if (dist > 1f) toFinger * (proximity * MAGNET_PULL_PX / dist) else Offset.Zero
        )
    }

    private fun isOnTarget(position: Offset): Boolean =
        cancelBounds?.inflate(CANCEL_HOVER_SLANT_PX)?.contains(position) == true
}

/** How near the finger is to the cancel target, from 0 to 1, and how far that draws the target to it. */
internal class CancelMagnet(val proximity: Float, val pull: Offset)

/**
 * Push-to-talk release is tracked globally: while holding, lifting the finger
 * ANYWHERE on the screen stops — sending, or cancelling when hovering the
 * cancel target. On a 1.4" round screen it is too easy to drift off the small
 * mic button (the scrollable parent steals the pointer mid-drag), so the
 * button alone must not own the release.
 */
internal fun Modifier.endsRecordingOnLift(
    voice: VoiceNoteController,
    slideToCancel: SlideToCancel
): Modifier = pointerInput(voice) {
    awaitPointerEventScope {
        var finger: PointerId? = null
        var downAt = Offset.Zero
        var hasMoved = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (!voice.isHolding) {
                slideToCancel.lift()
                // The finger that lands now may be the one that starts a recording.
                event.changes.firstOrNull { it.changedToDown() }?.let {
                    finger = it.id
                    downAt = it.position
                    hasMoved = false
                }
                continue
            }
            // Only the finger that holds counts, not a palm on the edge.
            val change = event.changes.firstOrNull { it.id == finger } ?: continue
            if ((change.position - downAt).getDistance() > viewConfiguration.touchSlop) hasMoved = true
            val cancel = slideToCancel.moveTo(change.position)
            voice.cancelArmed = cancel
            if (change.changedToUpIgnoreConsumed()) {
                slideToCancel.lift()
                // Nothing below has seen the event yet: a lift that is already
                // consumed means that the system took the touch away.
                if (cancel || change.isConsumed) voice.cancel()
                // A flick through the list that began on the microphone is no tap.
                else voice.release(isTap = !hasMoved)
            }
        }
    }
}

/** Tactile tick each time the finger enters or leaves the cancel target. */
@Composable
@NonRestartableComposable
internal fun CancelTargetTicks(isHovering: Boolean, isHolding: Boolean) {
    val context = LocalContext.current
    var hoverHapticState by remember { mutableStateOf(false) }
    LaunchedEffect(isHovering, isHolding) {
        if (!isHolding) {
            hoverHapticState = false
        } else if (isHovering != hoverHapticState) {
            WearHaptics.tick(context)
            hoverHapticState = isHovering
        }
    }
}

// Extra finger slack (px, ~28dp at watch density) around the cancel target so the snap
// engages as the finger approaches, not only on exact contact.
private const val CANCEL_HOVER_SLANT_PX = 56f
// Magnetic zone geometry (px at watch density): the button starts reacting at
// MAGNET_OUTER_PX from its center and fully blushes at MAGNET_INNER_PX (~the activation
// boundary); it leans toward the finger by up to MAGNET_PULL_PX.
private const val MAGNET_OUTER_PX = 170f
private const val MAGNET_INNER_PX = 104f
private const val MAGNET_PULL_PX = 22f
