package com.bitchat.android.ui.composer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.bitchat.android.features.voice.AudioWaveformExtractor
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.features.voice.VoiceWaveformCache
import com.bitchat.android.ui.theme.BitchatMotion

/*
 * The action cluster inside the composer's pill, and how its buttons come and go.
 */

/**
 * Slides away while recording rather than vanishing, so the field and its waveform do not jump
 * sideways under the user's thumb.
 */
@Composable
internal fun RowScope.BridgeScopeSlot(isVisible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandHorizontally(
            tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Start,
        ),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkHorizontally(
            tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Start,
        ),
    ) {
        content()
    }
}

/** Room for a button that is only there at times, beside the one that always is. */
@Composable
internal fun RowScope.SideActionSlot(isVisible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
            expandHorizontally(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
            shrinkHorizontally(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing))
    ) {
        content()
    }
}

/** What the button at the end of the field does. */
internal enum class ComposerAction { Send, Microphone, None }

/**
 * The microphone turns into send once there is something to send. AnimatedContent cross-fades and
 * scales between the two, and SizeTransform animates the width change.
 */
@Composable
internal fun SendOrRecordSwap(
    action: ComposerAction,
    modifier: Modifier = Modifier,
    content: @Composable (action: ComposerAction) -> Unit,
) {
    AnimatedContent(
        targetState = action,
        contentAlignment = Alignment.CenterEnd,
        transitionSpec = {
            (
                fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                    scaleIn(
                        initialScale = 0.7f,
                        animationSpec = tween(
                            BitchatMotion.STANDARD_MS,
                            easing = FastOutSlowInEasing
                        )
                    )
            ).togetherWith(
                fadeOut(tween(BitchatMotion.QUICK_MS)) +
                    scaleOut(
                        targetScale = 0.7f,
                        animationSpec = tween(
                            BitchatMotion.QUICK_MS,
                            easing = FastOutSlowInEasing
                        )
                    )
            ) using SizeTransform(clip = false) { _, _ ->
                tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
            }
        },
        modifier = modifier,
        label = "composerActions"
    ) { shownAction ->
        content(shownAction)
    }
}

/** The microphone, with the way to cancel beside it while it records. */
@Composable
internal fun RowScope.RecordingControls(
    recording: ComposerRecordingState,
    cancelSlide: CancelSlide,
    /** Someone is talking live, which lights up the microphone. */
    courtesyActive: Boolean,
    recorderFactory: (() -> VoiceRecorder)?,
    onOpenWalkieTalkie: (() -> Unit)?,
    onStart: (isLive: Boolean) -> Unit,
    onHoldNeeded: () -> Unit,
    onProblem: (ComposerProblem) -> Unit,
    onFinish: (filePath: String) -> Unit,
) {
    val density = LocalDensity.current
    // The slide-to-cancel target sits well clear of the record button (the attach button's slot
    // plus a gap), rests as a cancel disc, leans toward an approaching finger and snaps red on
    // hover.
    SideActionSlot(isVisible = recording.isRecording) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RecordingCancelButton(
                hover = cancelSlide.isOver,
                proximity = cancelSlide.proximity,
                pull = cancelSlide.pull,
                onBounds = { recording.cancelBounds = it }
            )
            Spacer(Modifier.width(16.dp))
        }
    }

    VoiceRecordButton(
        isRecording = recording.isRecording,
        recorderFactory = recorderFactory,
        courtesyActive = courtesyActive,
        onOpenWalkieTalkie = onOpenWalkieTalkie,
        shouldCancel = { position -> recording.isOverCancel(position, density) },
        onTrackFinger = { recording.cancelFinger = it },
        onStart = onStart,
        onAmplitude = { amplitude, elapsedMs -> recording.measure(amplitude, elapsedMs) },
        onFull = { recording.markFull() },
        onHoldNeeded = onHoldNeeded,
        onProblem = onProblem,
        onFinish = { path ->
            recording.finish()
            cacheWaveform(path)
            onFinish(path)
        },
        onCancel = { recording.cancel() }
    )
}

/** Reads the waveform from the actual audio file, so it matches the receiver's rendering. */
private fun cacheWaveform(path: String) {
    AudioWaveformExtractor.extractAsync(path, sampleCount = 120) { arr ->
        if (arr != null) {
            try {
                VoiceWaveformCache.put(path, arr)
            } catch (_: Exception) {}
        }
    }
}
