package com.bitchat.watch.ui.chat

import android.content.Context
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
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.bitchat.watch.ui.WearHaptics

/**
 * Slide-to-cancel: while recording, the finger's position is tracked globally; the overlay's mic
 * button reports its bounds and becomes the cancel target when the finger hovers it (with generous
 * slack so the snap engages on approach).
 */
@Stable
internal class SlideToCancel {
    var cancelBounds by mutableStateOf<Rect?>(null)
    private var fingerPos by mutableStateOf(Offset.Zero)
    private var fingerActive by mutableStateOf(false)

    val isHovering: Boolean get() = fingerActive && isOnTarget(fingerPos)

    fun moveTo(position: Offset) {
        fingerPos = position
        fingerActive = true
    }

    /** Returns whether the finger was lifted on the cancel target. */
    fun liftAt(position: Offset): Boolean {
        val cancel = isOnTarget(position)
        fingerActive = false
        return cancel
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
 * Push-to-talk release is tracked globally: once recording, lifting the finger
 * ANYWHERE on the screen stops — sending, or cancelling when hovering the
 * cancel target. On a 1.4" round screen it is too easy to drift off the small
 * mic button (the scrollable parent steals the pointer mid-drag), so the
 * button alone must not own the release.
 */
internal fun Modifier.stopsRecordingOnLift(
    voice: VoiceNoteController,
    slideToCancel: SlideToCancel,
    context: Context
): Modifier = pointerInput(voice) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (!voice.recording) continue
            val change = event.changes.firstOrNull() ?: continue
            slideToCancel.moveTo(change.position)
            if (event.changes.any { it.changedToUp() }) {
                if (slideToCancel.liftAt(change.position)) {
                    WearHaptics.reject(context)
                    voice.stop(send = false)
                } else {
                    voice.stop(send = true)
                }
            }
        }
    }
}

/** Tactile tick each time the finger enters or leaves the cancel target. */
@Composable
@NonRestartableComposable
internal fun CancelTargetTicks(isHovering: Boolean, isRecording: Boolean) {
    val context = LocalContext.current
    var hoverHapticState by remember { mutableStateOf(false) }
    LaunchedEffect(isHovering, isRecording) {
        if (!isRecording) {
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
