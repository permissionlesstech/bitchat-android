package com.bitchat.android.ui.composer

import android.content.Context
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.ui.media.VoiceNotePlayback
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** A recording ends here. It still waits for the finger to lift before it is sent. */
internal const val MaxRecordingMs = 10_000L

/** A hold this short was more likely meant as a tap, so it explains itself instead of failing. */
private const val TooShortMs = 1_000L

/**
 * What [VoiceRecordButton] was given to report to. A gesture outlives many recompositions, so it
 * asks for the latest each time.
 */
internal class VoiceRecordCallbacks(
    val recorderFactory: (() -> VoiceRecorder)?,
    val shouldCancel: (Offset) -> Boolean,
    val onTrackFinger: (Offset?) -> Unit,
    val onOpenWalkieTalkie: (() -> Unit)?,
    val onStart: (isLive: Boolean) -> Unit,
    val onAmplitude: (amplitude: Int, elapsedMs: Long) -> Unit,
    val onFull: () -> Unit,
    val onFinish: (filePath: String) -> Unit,
    val onCancel: () -> Unit,
    val onHoldNeeded: () -> Unit,
    val onProblem: (ComposerProblem) -> Unit,
)

/** The recording that runs while the microphone is held, from the first sound to its file. */
@Stable
internal class HeldRecording(
    private val scope: CoroutineScope,
    private val callbacks: State<VoiceRecordCallbacks>,
    private val view: View,
    private val haptic: HapticFeedback,
) {
    var isCapturing by mutableStateOf(false)
        private set

    /** How much of the longest recording is used up. */
    var usedUp by mutableFloatStateOf(0f)
        private set

    /** The longest recording is there, so there is no last syllable left to wait for. */
    var isFull = false
        private set

    private var recorder: VoiceRecorder? = null
    private var recordedFilePath: String? = null
    private var recordingStart = 0L
    private var ampJob: Job? = null

    /** Returns false if the recorder refused to start. */
    fun start(context: Context): Boolean {
        // Or the microphone would pick up the note that is playing.
        VoiceNotePlayback.getInstance(context).pause()
        val rec = callbacks.value.recorderFactory?.invoke() ?: VoiceRecorder(context)
        val startedFile = rec.start()
        if (startedFile == null) {
            // Make sure the caller does not sit in a recording state that never began.
            runCatching { rec.stop(canceled = true) }
            callbacks.value.onCancel()
            callbacks.value.onProblem(ComposerProblem.RecordingFailed)
            return false
        }

        recorder = rec
        recordedFilePath = startedFile.absolutePath
        recordingStart = SystemClock.uptimeMillis()
        usedUp = 0f
        isFull = false
        isCapturing = true
        callbacks.value.onStart(rec.isLive)
        buzz()

        ampJob?.cancel()
        ampJob = scope.launch { pollAmplitude() }
        return true
    }

    private suspend fun pollAmplitude() {
        while (currentCoroutineContext().isActive && isCapturing) {
            val amp = recorder?.pollAmplitude() ?: 0
            val elapsed = SystemClock.uptimeMillis() - recordingStart
            usedUp = (elapsed.toFloat() / MaxRecordingMs).coerceIn(0f, 1f)
            callbacks.value.onAmplitude(amp, elapsed)

            if (elapsed >= MaxRecordingMs) {
                isFull = true
                recorder?.finishInput()
                buzz()
                callbacks.value.onFull()
                break
            }
            delay(80)
        }
    }

    /** Hands over the file, or throws it away on [cancel]. */
    fun stop(cancel: Boolean) {
        if (isCapturing) {
            val heldMs = SystemClock.uptimeMillis() - recordingStart
            val file = recorder?.stop(canceled = cancel)
            isCapturing = false
            recorder = null
            val path = file?.absolutePath ?: recordedFilePath?.takeIf { File(it).isFile }
            recordedFilePath = null
            if (cancel) {
                path?.let { runCatching { File(it).delete() } }
                try {
                    view.performHapticFeedback(HapticFeedbackConstants.REJECT)
                } catch (_: Exception) {
                }
                callbacks.value.onCancel()
            } else {
                buzz()
                if (!path.isNullOrBlank()) {
                    callbacks.value.onFinish(path)
                } else {
                    callbacks.value.onCancel()
                    if (heldMs < TooShortMs) callbacks.value.onHoldNeeded()
                    else callbacks.value.onProblem(ComposerProblem.RecordingFailed)
                }
            }
        }
        ampJob?.cancel()
        ampJob = null
    }

    /**
     * Last line of defence: if the button is removed while capturing — the cluster swapping to
     * send, the sheet closing, the screen going away — release the recorder and tell the caller,
     * so nothing is left holding the microphone or showing a recording UI.
     */
    fun abandon() {
        ampJob?.cancel()
        ampJob = null
        if (isCapturing) {
            isCapturing = false
            runCatching { recorder?.stop(canceled = true) }
            recorder = null
            recordedFilePath = null
            callbacks.value.onTrackFinger(null)
            callbacks.value.onCancel()
        }
    }

    private fun buzz() {
        try {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        } catch (_: Exception) {
        }
    }
}
