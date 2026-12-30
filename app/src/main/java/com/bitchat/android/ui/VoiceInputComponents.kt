package com.bitchat.android.ui

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.onboarding.MicrophonePermission
import com.bitchat.android.onboarding.PermissionRequester
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.media.VoiceNotePlayback
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * How long the button ignores presses after entering composition.
 *
 * The action cluster swaps send out for camera+microphone the instant the field is cleared, which
 * puts the microphone exactly where the send button was a frame earlier. Tapping send quickly
 * could hand the microphone a pointer-down whose matching pointer-up had already been delivered
 * to the send button that no longer exists — leaving the gesture waiting for a release that will
 * never come, stuck in "recording" until the composable is disposed. Refusing presses until the
 * swap animation has settled removes that whole class of failure.
 */
private const val ArmDelayMs = 350L

/** A recording ends here. It still waits for the finger to lift before it is sent. */
internal const val MaxRecordingMs = 10_000L

/** A hold this short was more likely meant as a tap, so it explains itself instead of failing. */
private const val TooShortMs = 1_000L

/** How wide the ring around the button is that fills up as the recording does. */
private val LimitRingWidth = 2.5.dp
private val LimitRingSize = 40.dp

/** Tail kept after release so the last syllable is not clipped. */
private const val ReleaseTailMs = 500L

/**
 * The composer's microphone: tap for the walkie-talkie, long-press to record inline.
 *
 * A press becomes a recording at the platform's long-press timeout, which also honours the
 * user's touch-and-hold accessibility setting. Anything shorter is a tap, so an unhurried tap
 * never sends a stray voice note.
 */
@Composable
fun VoiceRecordButton(
    modifier: Modifier = Modifier,
    recorderFactory: (() -> VoiceRecorder)? = null,
    courtesyActive: Boolean = false,
    /**
     * Recording state as the composer sees it. Drives the active tint so the button and the
     * pill's border change together instead of one lagging the other.
     */
    isRecording: Boolean = false,
    /**
     * Consulted the instant the finger lifts, with the final pointer position in root
     * coordinates: when it lands inside the slide-to-cancel target, the recording is
     * discarded instead of sent. Receiving the position here (instead of reading composed
     * state) keeps the verdict exact even for a slide-and-lift within a single frame.
     */
    shouldCancel: (Offset) -> Boolean = { false },
    /**
     * Finger position in root coordinates while a capture is live (drives the magnetic
     * cancel target); null once the gesture ends.
     */
    onTrackFinger: (Offset?) -> Unit = {},
    /** Opens the walkie-talkie on a tap; null where the conversation has no live voice route. */
    onOpenWalkieTalkie: (() -> Unit)? = null,
    onStart: (isLive: Boolean) -> Unit,
    onAmplitude: (amplitude: Int, elapsedMs: Long) -> Unit,
    /** The recording reached its limit. It is kept, and [onFinish] follows when the finger lifts. */
    onFull: () -> Unit = {},
    onFinish: (filePath: String) -> Unit,
    /**
     * Invoked whenever a recording ends without producing a file — permission denied, recorder
     * failure, the button being torn down mid-capture, or a deliberate slide-to-cancel.
     */
    onCancel: () -> Unit = {},
    /** Tapped where only a hold does something, or let go too early to have said anything. */
    onHoldNeeded: () -> Unit = {},
    onProblem: (ComposerProblem) -> Unit = {},
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val latestOnHoldNeeded = rememberUpdatedState(onHoldNeeded)
    val latestOnProblem = rememberUpdatedState(onProblem)
    lateinit var micPermission: PermissionRequester
    micPermission = rememberPermissionRequester(MicrophonePermission) { granted ->
        if (granted) {
            latestOnHoldNeeded.value()
        } else if (micPermission.isBlocked) {
            latestOnProblem.value(ComposerProblem.MicrophoneBlocked)
        }
    }

    var isCapturing by remember { mutableStateOf(false) }
    var isPressed by remember { mutableStateOf(false) }
    // How much of the longest recording is used up.
    var usedUp by remember { mutableFloatStateOf(0f) }
    val ringColor = LocalPaperPalette.current.accentRed
    val ringStrength = animateFloatAsState(
        targetValue = if (isCapturing) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "limitRing"
    )
    var recorder by remember { mutableStateOf<VoiceRecorder?>(null) }
    var recordedFilePath by remember { mutableStateOf<String?>(null) }
    var recordingStart by remember { mutableStateOf(0L) }
    var buttonCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val scope = rememberCoroutineScope()
    var ampJob by remember { mutableStateOf<Job?>(null) }

    // Ensure latest callbacks are used inside gesture coroutine
    val latestOnStart = rememberUpdatedState(onStart)
    val latestOnAmplitude = rememberUpdatedState(onAmplitude)
    val latestOnFull = rememberUpdatedState(onFull)
    val latestOnFinish = rememberUpdatedState(onFinish)
    val latestOnCancel = rememberUpdatedState(onCancel)
    val latestShouldCancel = rememberUpdatedState(shouldCancel)
    val latestOnTrackFinger = rememberUpdatedState(onTrackFinger)
    val latestRecorderFactory = rememberUpdatedState(recorderFactory)
    val latestOnOpenWalkieTalkie = rememberUpdatedState(onOpenWalkieTalkie)

    // Set when this instance was composed, so presses inherited from whatever occupied this spot
    // beforehand can be rejected.
    val composedAt = remember { SystemClock.uptimeMillis() }

    fun buzz() {
        try {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        } catch (_: Exception) {
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val latestLifecycleOwner = rememberUpdatedState(lifecycleOwner)
    var cancelGeneration by remember { mutableIntStateOf(0) }
    var stopJob by remember { mutableStateOf<Job?>(null) }

    // Leaving the foreground or composition (screen lock, app switch, sheet closing) must never
    // keep the microphone open or let an arm window or release tail finish in the background.
    LifecycleResumeEffect(Unit, lifecycleOwner) {
        onPauseOrDispose {
            ampJob?.cancel()
            ampJob = null
            if (isCapturing) {
                val activeRecorder = recorder
                val activePath = recordedFilePath
                isCapturing = false
                recorder = null
                recordedFilePath = null
                cancelGeneration++
                latestOnTrackFinger.value(null)
                latestOnCancel.value()
                if (scope.isActive) {
                    stopJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        withContext(NonCancellable + ioDispatcher) {
                            runCatching { activeRecorder?.stop(canceled = true)?.delete() }
                            activePath?.let { runCatching { File(it).delete() } }
                        }
                    }
                } else {
                    runCatching { activeRecorder?.stop(canceled = true)?.delete() }
                    activePath?.let { runCatching { File(it).delete() } }
                }
            } else if (isPressed) {
                cancelGeneration++
            }
        }
    }

    val openWalkieLabel = stringResource(com.bitchat.android.R.string.cd_open_walkie)

    // Same disc, same sizing and the same press feedback as the camera and send buttons.
    ComposerActionSurface(
        isActive = isRecording || isCapturing || courtesyActive,
        isPressed = isPressed || isCapturing,
        activeColor = if (courtesyActive && !isRecording && !isCapturing) {
            LocalPaperPalette.current.accentOrange
        } else if (isRecording || isCapturing) {
            LocalPaperPalette.current.accentRed
        } else androidx.compose.ui.graphics.Color.Unspecified,
        modifier = modifier
            .onGloballyPositioned { buttonCoords = it }
            .drawBehind {
                val strength = ringStrength.value
                if (strength == 0f) return@drawBehind
                val width = LimitRingWidth.toPx()
                val diameter = LimitRingSize.toPx() - width
                val arc = Size(diameter, diameter)
                val corner = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
                drawArc(ringColor.copy(alpha = 0.2f * strength), 0f, 360f, false, corner, arc, style = Stroke(width))
                drawArc(
                    ringColor.copy(alpha = strength), -90f, 360f * usedUp, false, corner, arc,
                    style = Stroke(width, cap = StrokeCap.Round)
                )
            }
            // The gesture below is invisible to screen readers, so the tap is declared here too.
            .semantics(mergeDescendants = true) {
                if (onOpenWalkieTalkie != null) {
                    role = Role.Button
                    onClick(label = openWalkieLabel) {
                        onOpenWalkieTalkie()
                        true
                    }
                }
            }
            .pointerInput(cancelGeneration) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startGeneration = cancelGeneration
                    // Guard 1: ignore anything arriving before the swap animation settled.
                    if (SystemClock.uptimeMillis() - composedAt < ArmDelayMs) {
                        return@awaitEachGesture
                    }
                    // Guard 2: never start a second capture while one is live or still closing.
                    if (isCapturing || stopJob?.isActive == true) return@awaitEachGesture

                    // Acknowledge the finger landing, before it is known to be a tap or a hold.
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

                    // Guard 3: recording requires a deliberate hold. An up inside the window is a
                    // tap, a stolen pointer is nothing at all; only the timeout means the finger
                    // is still down.
                    var stolenDuringArm = false
                    isPressed = true
                    val releasedEarly = try {
                        withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            waitForUpOrCancellation().also { if (it == null) stolenDuringArm = true }
                        }
                    } finally {
                        isPressed = false
                    }
                    if (stolenDuringArm) return@awaitEachGesture
                    if (
                        cancelGeneration != startGeneration ||
                        !latestLifecycleOwner.value.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    ) {
                        return@awaitEachGesture
                    }
                    val openWalkieTalkie = latestOnOpenWalkieTalkie.value
                    if (releasedEarly != null && openWalkieTalkie != null) {
                        // The walkie-talkie asks for the microphone itself, when its key is held.
                        openWalkieTalkie()
                        return@awaitEachGesture
                    }
                    if (!micPermission.isGranted) {
                        micPermission.request()
                        return@awaitEachGesture
                    }
                    if (releasedEarly != null) {
                        latestOnHoldNeeded.value()
                        return@awaitEachGesture
                    }

                    // Or the microphone would pick up the note that is playing.
                    VoiceNotePlayback.getInstance(context).pause()
                    val rec = latestRecorderFactory.value?.invoke() ?: VoiceRecorder(context)
                    val startedFile = rec.start()
                    if (startedFile == null) {
                        // Recorder refused to start; make sure the caller does not sit in a
                        // recording state that never began.
                        runCatching { rec.stop(canceled = true) }
                        latestOnCancel.value()
                        latestOnProblem.value(ComposerProblem.RecordingFailed)
                        return@awaitEachGesture
                    }

                    recorder = rec
                    recordedFilePath = startedFile.absolutePath
                    recordingStart = SystemClock.uptimeMillis()
                    usedUp = 0f
                    var isFull = false
                    isCapturing = true
                    latestOnStart.value(rec.isLive)
                    buzz()

                    ampJob?.cancel()
                    ampJob = scope.launch {
                        while (isActive && isCapturing) {
                            val amp = recorder?.pollAmplitude() ?: 0
                            val elapsed = SystemClock.uptimeMillis() - recordingStart
                            usedUp = (elapsed.toFloat() / MaxRecordingMs).coerceIn(0f, 1f)
                            latestOnAmplitude.value(amp, elapsed)

                            if (elapsed >= MaxRecordingMs) {
                                isFull = true
                                recorder?.finishInput()
                                buzz()
                                latestOnFull.value()
                                break
                            }
                            delay(80)
                        }
                    }

                    // Track the finger in root coordinates until it lifts, so the composer can
                    // run the magnetic slide-to-cancel target. A cancelled pointer (for example
                    // screen lock, incoming call, or system gesture) discards the recording
                    // instead of sending it.
                    var finalPos: Offset? = null
                    var pointerCanceled = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                        if (!change.pressed) {
                            pointerCanceled = !change.changedToUp()
                            if (!pointerCanceled) {
                                finalPos = buttonCoords?.takeIf { it.isAttached }?.localToRoot(change.position)
                            }
                            break
                        }
                        finalPos = buttonCoords?.takeIf { it.isAttached }?.localToRoot(change.position)
                        finalPos?.let { latestOnTrackFinger.value(it) }
                    }

                    // Cancelling discards immediately; sending keeps a short tail so the last
                    // syllable is not clipped (an early pointer event simply ends the tail).
                    // The verdict is computed from the final pointer coordinate directly —
                    // reading recomposed state here could be one frame stale.
                    val cancel = pointerCanceled || finalPos?.let { latestShouldCancel.value(it) } == true
                    latestOnTrackFinger.value(null)
                    if (isCapturing && !cancel && !isFull) {
                        withTimeoutOrNull(ReleaseTailMs) { awaitPointerEvent() }
                    }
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
                            latestOnCancel.value()
                        } else {
                            buzz()
                            if (!path.isNullOrBlank()) {
                                latestOnFinish.value(path)
                            } else {
                                latestOnCancel.value()
                                if (heldMs < TooShortMs) latestOnHoldNeeded.value()
                                else latestOnProblem.value(ComposerProblem.RecordingFailed)
                            }
                        }
                    }
                    ampJob?.cancel()
                    ampJob = null
                }
            }
    ) { tint ->
        Icon(
            imageVector = PaperIcons.Mic,
            contentDescription = stringResource(com.bitchat.android.R.string.cd_record_voice),
            tint = tint,
            modifier = Modifier.size(ComposerIconSize)
        )
    }
}
