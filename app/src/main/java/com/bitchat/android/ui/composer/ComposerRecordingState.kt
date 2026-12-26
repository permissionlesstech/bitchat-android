package com.bitchat.android.ui.composer

import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/**
 * What the composer knows of the voice note being recorded: what the microphone reports, and where
 * the finger is while it slides towards the cancel button.
 */
@Stable
internal class ComposerRecordingState {
    var isRecording by mutableStateOf(false)
        private set
    var isLive by mutableStateOf(false)
        private set
    var elapsedMs by mutableLongStateOf(0L)
        private set
    var amplitude by mutableIntStateOf(0)
        private set
    var isFull by mutableStateOf(false)
        private set

    /** The conversation a voice note was started in, which is where it goes. */
    var startedFor: Pair<String?, String?> = null to null
        private set

    /** The cancel button's place and the finger's, both in root coordinates. */
    var cancelBounds by mutableStateOf<Rect?>(null)
    var cancelFinger by mutableStateOf<Offset?>(null)

    fun start(peerID: String?, channel: String?, live: Boolean) {
        startedFor = peerID to channel
        isRecording = true
        isLive = live
        isFull = false
        elapsedMs = 0L
        amplitude = 0
    }

    fun measure(amplitude: Int, elapsedMs: Long) {
        this.amplitude = amplitude
        this.elapsedMs = elapsedMs
    }

    fun markFull() {
        isFull = true
    }

    /**
     * The time and the mark for live stay as they are while they fade out. The next recording
     * starts them anew.
     */
    fun finish() {
        isRecording = false
    }

    /**
     * Any capture that ends without a file must clear the recording state here too, otherwise the
     * pill stays red with a live waveform over an empty field.
     */
    fun cancel() {
        isRecording = false
    }

    fun isOverCancel(position: Offset, density: Density): Boolean {
        val slackPx = with(density) { 4.dp.toPx() }
        return cancelBounds?.inflate(slackPx)?.contains(position) == true
    }

    /**
     * Slide-to-cancel: while recording, the mic button streams the finger position here; the cancel
     * disc beside it reports its bounds. Approaching the disc makes it lean toward the finger and
     * blush red; only entering it activates cancel.
     */
    fun cancelSlide(density: Density): CancelSlide {
        val finger = cancelFinger
        val center = cancelBounds?.center
        if (finger == null || center == null) return CancelSlide(isOver = false, proximity = 0f, pull = Offset.Zero)
        val toFinger = finger - center
        val dist = toFinger.getDistance()
        val outer = with(density) { 36.dp.toPx() }
        val inner = with(density) { 18.dp.toPx() }
        val proximity = ((outer - dist) / (outer - inner)).coerceIn(0f, 1f)
        return CancelSlide(
            isOver = isOverCancel(finger, density),
            proximity = proximity,
            pull = if (dist > 1f) {
                toFinger * (proximity * with(density) { 12.dp.toPx() } / dist)
            } else Offset.Zero
        )
    }
}

/** What a finger near the cancel button does to it. */
internal data class CancelSlide(val isOver: Boolean, val proximity: Float, val pull: Offset)

/** A firm, physical click each time the finger enters or leaves the cancel target. */
@Composable
@NonRestartableComposable
internal fun CancelTargetHaptics(isRecording: Boolean, isOverCancel: Boolean) {
    val view = LocalView.current
    var hapticState by remember { mutableStateOf(false) }
    LaunchedEffect(isOverCancel, isRecording) {
        if (!isRecording) {
            hapticState = false
        } else if (isOverCancel != hapticState) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            hapticState = isOverCancel
        }
    }
}
