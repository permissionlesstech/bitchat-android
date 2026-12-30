package com.bitchat.watch.ui.chat

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.features.voice.normalizeAmplitudeSample
import com.bitchat.watch.ui.WearHaptics
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val MAX_VOICE_NOTE_MS = 10_000L
private const val MIN_RECORDING_MS = 600L
private const val AMPLITUDE_POLL_MS = 80L
private const val LIVE_BARS = 32

/** What the recording view shows. */
enum class VoiceRecordPhase {
    CLOSED,

    /** Recording for as long as the finger stays down. */
    HOLDING,

    /** Open, with the microphone off, until the button in the middle is tapped. */
    READY,

    /** Recording without a finger, until the button in the middle is tapped again. */
    HANDS_FREE,
}

/**
 * Records a voice note in one of two ways. Holding the microphone records until the finger lifts.
 * A tap on it opens the recording view instead, where one tap starts and the next one sends.
 *
 * 10 s cap, ~80 ms amplitude polls into a rolling live-waveform buffer. Hoisted to screen level so
 * the full-screen overlay can render outside the edge-button slot.
 */
class VoiceNoteController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val recorderFactory: () -> VoiceRecorder,
    private val onSendVoice: (String) -> Unit
) {
    private var recorder: VoiceRecorder? = null

    var phase by mutableStateOf(VoiceRecordPhase.CLOSED)
        private set
    val isOpen: Boolean get() = phase != VoiceRecordPhase.CLOSED
    val isHolding: Boolean get() = phase == VoiceRecordPhase.HOLDING
    val recording: Boolean get() = isHolding || phase == VoiceRecordPhase.HANDS_FREE

    /** Whether the last attempt to record failed because the microphone could not be opened. */
    var micUnavailable by mutableStateOf(false)
        private set
    var isLive by mutableStateOf(false)
        private set
    var elapsedMs by mutableLongStateOf(0L)
        private set
    var liveSamples by mutableStateOf(FloatArray(LIVE_BARS))
        private set

    /** Whether lifting the finger now would cancel. The length limit respects it too. */
    var cancelArmed = false

    private var pollJob: Job? = null
    private var startedAt = 0L

    /** The finger went down on the microphone. Recording starts at once, so that no word is lost. */
    fun press() {
        if (!isOpen) start(VoiceRecordPhase.HOLDING)
    }

    /**
     * The finger lifted: sends what was said. If that was too short to be a message, a tap
     * ([isTap]) opens the view for recording in two steps, and a stray swipe closes it.
     */
    fun release(isTap: Boolean) {
        if (isHolding) finish(reopenIfShort = isTap)
    }

    /** Opens the recording view with the microphone off. */
    fun open() {
        if (!isOpen) showReady()
    }

    /** The button in the middle of the open view: starts, then sends. */
    fun tap() {
        when (phase) {
            VoiceRecordPhase.READY -> start(VoiceRecordPhase.HANDS_FREE)
            VoiceRecordPhase.HANDS_FREE -> finish(reopenIfShort = true)
            else -> Unit
        }
    }

    /** Closes the view on the user's wish; what was recorded is thrown away. */
    fun cancel() {
        if (recording) WearHaptics.reject(context)
        close()
    }

    /** Like [cancel], without a sign: the screen is gone. */
    fun close() {
        discard()
        phase = VoiceRecordPhase.CLOSED
    }

    private fun start(next: VoiceRecordPhase) {
        val activeRecorder = recorderFactory()
        if (activeRecorder.start() == null) {
            WearHaptics.reject(context)
            showReady(micUnavailable = true)
            return
        }
        recorder = activeRecorder
        isLive = activeRecorder.isLive
        startedAt = SystemClock.elapsedRealtime()
        elapsedMs = 0L
        liveSamples = FloatArray(LIVE_BARS)
        micUnavailable = false
        cancelArmed = false
        phase = next
        WearHaptics.knock(context)
        pollJob = scope.launch {
            while (true) {
                delay(AMPLITUDE_POLL_MS)
                val amp = normalizeAmplitudeSample(recorder?.pollAmplitude() ?: 0)
                liveSamples = liveSamples.copyOfRange(1, LIVE_BARS) + amp
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                elapsedMs = elapsed
                if (elapsed >= MAX_VOICE_NOTE_MS) {
                    if (isHolding && cancelArmed) cancel() else finish(reopenIfShort = false)
                    break
                }
            }
        }
    }

    private fun finish(reopenIfShort: Boolean) {
        val isShort = SystemClock.elapsedRealtime() - startedAt < MIN_RECORDING_MS
        // The recorder has the last word: it may have caught less than the clock says.
        val file = endRecorder(canceled = isShort)
        if (isShort || file == null) {
            file?.delete()
            if (reopenIfShort) showReady() else phase = VoiceRecordPhase.CLOSED
            return
        }
        phase = VoiceRecordPhase.CLOSED
        WearHaptics.click(context)
        onSendVoice(file.absolutePath)
    }

    private fun showReady(micUnavailable: Boolean = false) {
        this.micUnavailable = micUnavailable
        elapsedMs = 0L
        liveSamples = FloatArray(LIVE_BARS)
        phase = VoiceRecordPhase.READY
    }

    private fun discard() {
        endRecorder(canceled = true)?.delete()
    }

    private fun endRecorder(canceled: Boolean): File? {
        pollJob?.cancel()
        pollJob = null
        val file = recorder?.stop(canceled)
        recorder = null
        isLive = false
        return file
    }
}

@Composable
fun rememberVoiceNoteController(
    recorderFactory: () -> VoiceRecorder,
    onSendVoice: (String) -> Unit
): VoiceNoteController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The mesh may not be up yet when the chat is first shown.
    val latestFactory by rememberUpdatedState(recorderFactory)
    val latestOnSend by rememberUpdatedState(onSendVoice)
    val voice = remember {
        VoiceNoteController(context, scope, { latestFactory() }, { latestOnSend(it) })
    }
    // Without a finger to hold it, the microphone must not outlive the chat or the app in front.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { voice.close() }
    DisposableEffect(voice) { onDispose { voice.close() } }
    return voice
}
