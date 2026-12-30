package com.bitchat.android.ui.walkie

import com.bitchat.android.features.voice.VoiceRecorder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Metadata for a completed walkie-talkie recording passed to [WalkieTransmitter]'s clip callback. */
data class WalkieRecordedClip(
    val filePath: String,
    val burstIDHex: String?,
    val durationMs: Long,
    val streamedLiveOverMesh: Boolean
)

/** The capture side of one hold. [VoiceRecorder] in the app; a fake in tests. */
interface WalkieRecorder {
    /** True when audio streams to listeners while it is captured. Valid after [start]. */
    val isLive: Boolean
    val burstIDHex: String? get() = null
    val lastDurationMs: Long get() = 0L
    val streamedLiveOverMesh: Boolean get() = isLive
    fun start(): File?
    fun pollAmplitude(): Int
    fun finishInput() {}
    fun stop(canceled: Boolean): File?
}

fun VoiceRecorder.asWalkieRecorder(): WalkieRecorder = object : WalkieRecorder {
    override val isLive: Boolean get() = this@asWalkieRecorder.isLive
    override val burstIDHex: String? get() = this@asWalkieRecorder.burstIDHex
    override val lastDurationMs: Long get() = this@asWalkieRecorder.lastDurationMs
    override val streamedLiveOverMesh: Boolean get() = this@asWalkieRecorder.streamedLiveOverMesh
    override fun start(): File? = this@asWalkieRecorder.start()
    override fun pollAmplitude(): Int = this@asWalkieRecorder.pollAmplitude()
    override fun finishInput() = this@asWalkieRecorder.finishInput()
    override fun stop(canceled: Boolean): File? = this@asWalkieRecorder.stop(canceled)
}

sealed interface WalkieTransmitState {
    data object Idle : WalkieTransmitState

    /** Pressed; the microphone is opening. */
    data object Starting : WalkieTransmitState

    data class OnAir(val startedAtMs: Long, val isLive: Boolean) : WalkieTransmitState

    /** Released; the short tail is being captured before the note is sealed and sent. */
    data class Sending(val isLive: Boolean) : WalkieTransmitState
}

enum class WalkieOutcome {
    SENT,

    /** Sent automatically because the hold reached [WalkieTalkieRules.MAX_TRANSMISSION_MS]. */
    SENT_AT_LIMIT,
    CANCELED,
    TOO_SHORT,
    FAILED
}

/**
 * One press-and-hold transmission at a time: opens the recorder on press, meters it while held,
 * and on release either seals and sends the note or throws it away.
 *
 * Every path that opens the microphone closes it, including the hosting scope being cancelled
 * mid-hold, so leaving the screen can never leave the microphone running.
 */
class WalkieTransmitter(
    private val scope: CoroutineScope,
    private val recorderFactory: () -> WalkieRecorder,
    private val onSend: (filePath: String) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val meterIntervalMs: Long = 50L,
    private val onSendClip: ((WalkieRecordedClip) -> Unit)? = null
) {
    private val _state = MutableStateFlow<WalkieTransmitState>(WalkieTransmitState.Idle)
    val state: StateFlow<WalkieTransmitState> = _state.asStateFlow()

    private val _micLevel = MutableStateFlow(0f)
    /** Microphone loudness while on air, 0..1. */
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _outcomes = MutableSharedFlow<WalkieOutcome>(extraBufferCapacity = 8)
    val outcomes: SharedFlow<WalkieOutcome> = _outcomes.asSharedFlow()

    /** Completed with `true` to cancel, `false` to send. */
    @Volatile private var release: CompletableDeferred<Boolean>? = null
    @Volatile private var transmitJob: Job? = null

    /** Starts a transmission. Returns false when one is already in progress. */
    fun press(): Boolean {
        if (_state.value != WalkieTransmitState.Idle) return false
        val signal = CompletableDeferred<Boolean>()
        release = signal
        _state.value = WalkieTransmitState.Starting
        val job = scope.launch(start = CoroutineStart.LAZY) { transmit(signal) }
        transmitJob = job
        job.invokeOnCompletion {
            if (transmitJob === job) {
                transmitJob = null
                release = null
                _micLevel.value = 0f
                _state.value = WalkieTransmitState.Idle
            }
        }
        job.start()
        return true
    }

    /** Ends the current hold. Safe to call when nothing is on air. */
    fun release(cancel: Boolean) {
        release?.complete(cancel)
    }

    /**
     * Aborts an active transmission across [WalkieTransmitState.Starting],
     * [WalkieTransmitState.OnAir], and [WalkieTransmitState.Sending], closing the
     * microphone and discarding the audio without emitting a user-facing outcome.
     */
    fun cancel() {
        transmitJob?.cancel()
    }

    private suspend fun CoroutineScope.transmit(signal: CompletableDeferred<Boolean>) {
        val recorder = runCatching(recorderFactory).getOrNull()
        if (recorder == null) {
            finish(WalkieOutcome.FAILED)
            return
        }
        var meter: Job? = null
        var stopped = false
        var result: File? = null
        val outcome: WalkieOutcome
        try {
            val file = withContext(ioDispatcher) { runCatching { recorder.start() }.getOrNull() }
            if (file == null) {
                stopped = true
                withContext(NonCancellable + ioDispatcher) { runCatching { recorder.stop(canceled = true) } }
                ensureActive()
                finish(WalkieOutcome.FAILED)
                return
            }
            val startedAt = clock()
            val isLive = recorder.isLive
            _state.value = WalkieTransmitState.OnAir(startedAt, isLive)

            meter = launch {
                while (isActive) {
                    _micLevel.value = WalkieTalkieRules.micLevel(runCatching { recorder.pollAmplitude() }.getOrDefault(0))
                    delay(meterIntervalMs)
                }
            }
            // null: the hold ran into the cap and is sent as it stands.
            val cancel = withTimeoutOrNull(WalkieTalkieRules.MAX_TRANSMISSION_MS) { signal.await() }
            // Judge the hold itself, before the tail: the tail must not lift a tap over the minimum.
            val tooShort = cancel == false && clock() - startedAt < WalkieTalkieRules.MIN_TRANSMISSION_MS
            val discard = cancel == true || tooShort
            if (!discard) {
                _state.value = WalkieTransmitState.Sending(isLive)
                delay(WalkieTalkieRules.RELEASE_TAIL_MS)
            }
            meter.cancel()
            _micLevel.value = 0f

            if (!discard) {
                // Drain capture before committing live END, so a pause mid-drain still sends CANCELED.
                withContext(NonCancellable + ioDispatcher) {
                    runCatching { recorder.finishInput() }
                }
                ensureActive()
            }
            stopped = true
            // Discarded holds stop as canceled, so live listeners get the cancel and no note follows.
            withContext(NonCancellable + ioDispatcher) {
                result = runCatching { recorder.stop(canceled = discard) }.getOrNull()
            }
            ensureActive()
            outcome = when {
                cancel == true -> WalkieOutcome.CANCELED
                tooShort || result == null -> WalkieOutcome.TOO_SHORT
                cancel == null -> WalkieOutcome.SENT_AT_LIMIT
                else -> WalkieOutcome.SENT
            }
            if (outcome == WalkieOutcome.SENT || outcome == WalkieOutcome.SENT_AT_LIMIT) {
                val fileToSend = result!!
                result = null
                val durationMs = recorder.lastDurationMs.takeIf { it > 0L }
                    ?: (clock() - startedAt).coerceAtLeast(0L)
                val clip = WalkieRecordedClip(
                    filePath = fileToSend.absolutePath,
                    burstIDHex = recorder.burstIDHex,
                    durationMs = durationMs,
                    streamedLiveOverMesh = recorder.streamedLiveOverMesh
                )
                onSendClip?.invoke(clip) ?: onSend(clip.filePath)
            }
        } finally {
            meter?.cancel()
            if (!stopped) {
                // The hosting scope went away or cancel() interrupted the hold: close the mic and drop audio.
                _micLevel.value = 0f
                withContext(NonCancellable + ioDispatcher) {
                    runCatching { recorder.stop(canceled = true)?.delete() }
                }
            } else {
                result?.let { fileToDelete ->
                    withContext(NonCancellable + ioDispatcher) {
                        runCatching { fileToDelete.delete() }
                    }
                }
            }
        }
        finish(outcome)
    }

    private fun finish(outcome: WalkieOutcome) {
        transmitJob = null
        release = null
        _micLevel.value = 0f
        _state.value = WalkieTransmitState.Idle
        _outcomes.tryEmit(outcome)
    }
}
