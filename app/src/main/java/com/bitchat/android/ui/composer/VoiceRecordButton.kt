package com.bitchat.android.ui.composer

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.ComposerIconSize
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.onboarding.MicrophonePermission
import com.bitchat.android.onboarding.PermissionRequester
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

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
    onProblem: (ComposerProblem) -> Unit = {}
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val callbacks = rememberUpdatedState(
        VoiceRecordCallbacks(
            recorderFactory = recorderFactory,
            shouldCancel = shouldCancel,
            onTrackFinger = onTrackFinger,
            onOpenWalkieTalkie = onOpenWalkieTalkie,
            onStart = onStart,
            onAmplitude = onAmplitude,
            onFull = onFull,
            onFinish = onFinish,
            onCancel = onCancel,
            onHoldNeeded = onHoldNeeded,
            onProblem = onProblem,
        )
    )
    lateinit var micPermission: PermissionRequester
    micPermission = rememberPermissionRequester(MicrophonePermission) { granted ->
        if (granted) {
            callbacks.value.onHoldNeeded()
        } else if (micPermission.isBlocked) {
            callbacks.value.onProblem(ComposerProblem.MicrophoneBlocked)
        }
    }

    var isPressed by remember { mutableStateOf(false) }
    var buttonCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val scope = rememberCoroutineScope()
    val recording = remember { HeldRecording(scope, callbacks, view, haptic) }
    val ringStrength = animateFloatAsState(
        targetValue = if (recording.isCapturing) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "limitRing"
    )

    // Set when this instance was composed, so presses inherited from whatever occupied this spot
    // beforehand can be rejected.
    val composedAt = remember { SystemClock.uptimeMillis() }

    DisposableEffect(Unit) {
        onDispose { recording.abandon() }
    }

    // Same disc, same sizing and the same press feedback as the camera and send buttons.
    ComposerActionSurface(
        isActive = isRecording || recording.isCapturing || courtesyActive,
        isPressed = isPressed || recording.isCapturing,
        activeColor = if (courtesyActive && !isRecording && !recording.isCapturing) {
            LocalPaperPalette.current.accentOrange
        } else if (isRecording || recording.isCapturing) {
            LocalPaperPalette.current.accentRed
        } else Color.Unspecified,
        modifier = modifier
            .onGloballyPositioned { buttonCoords = it }
            .limitRing(recording, LocalPaperPalette.current.accentRed, ringStrength)
            .opensWalkieTalkie(onOpenWalkieTalkie, stringResource(R.string.cd_open_walkie))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Guard 1: ignore anything arriving before the swap animation settled.
                    if (SystemClock.uptimeMillis() - composedAt < ArmDelayMs) {
                        return@awaitEachGesture
                    }
                    // Guard 2: never start a second capture on top of a live one.
                    if (recording.isCapturing) return@awaitEachGesture

                    // Acknowledge the finger landing, before it is known to be a tap or a hold.
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

                    // Guard 3: recording requires a deliberate hold.
                    val press = awaitMicPress { isPressed = it }
                    if (press == MicPress.Stolen) return@awaitEachGesture
                    val openWalkieTalkie = callbacks.value.onOpenWalkieTalkie
                    if (press == MicPress.Tapped && openWalkieTalkie != null) {
                        // The walkie-talkie asks for the microphone itself, when its key is held.
                        openWalkieTalkie()
                        return@awaitEachGesture
                    }
                    if (!micPermission.isGranted) {
                        micPermission.request()
                        return@awaitEachGesture
                    }
                    if (press == MicPress.Tapped) {
                        callbacks.value.onHoldNeeded()
                        return@awaitEachGesture
                    }

                    if (!recording.start(context)) return@awaitEachGesture

                    val finalPos = trackUntilLifted(
                        pointer = down.id,
                        inRoot = { position -> buttonCoords?.takeIf { it.isAttached }?.localToRoot(position) },
                        onMove = { callbacks.value.onTrackFinger(it) }
                    )

                    // Cancelling discards immediately; sending keeps a short tail so the last
                    // syllable is not clipped (an early pointer event simply ends the tail).
                    // The verdict is computed from the final pointer coordinate directly —
                    // reading recomposed state here could be one frame stale.
                    val cancel = finalPos?.let { callbacks.value.shouldCancel(it) } == true
                    callbacks.value.onTrackFinger(null)
                    if (recording.isCapturing && !cancel && !recording.isFull) {
                        withTimeoutOrNull(ReleaseTailMs) { awaitPointerEvent() }
                    }
                    recording.stop(cancel)
                }
            }
    ) { tint ->
        Icon(
            imageVector = PaperIcons.Mic,
            contentDescription = stringResource(R.string.cd_record_voice),
            tint = tint,
            modifier = Modifier.size(ComposerIconSize)
        )
    }
}

private enum class MicPress { Tapped, Held, Stolen }

/**
 * An up inside the long-press window is a tap, a stolen pointer is nothing at all; only the timeout
 * means the finger is still down.
 */
private suspend fun AwaitPointerEventScope.awaitMicPress(onPressedChange: (Boolean) -> Unit): MicPress {
    var stolenDuringArm = false
    onPressedChange(true)
    val releasedEarly = try {
        withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            waitForUpOrCancellation().also { if (it == null) stolenDuringArm = true }
        }
    } finally {
        onPressedChange(false)
    }
    return when {
        stolenDuringArm -> MicPress.Stolen
        releasedEarly != null -> MicPress.Tapped
        else -> MicPress.Held
    }
}

/**
 * Tracks the finger in root coordinates until it lifts, so the composer can run the magnetic
 * slide-to-cancel target. A cancelled pointer (stolen by a scroller) ends the capture the same way
 * a lift does. Returns where the finger was last.
 */
private suspend fun AwaitPointerEventScope.trackUntilLifted(
    pointer: PointerId,
    inRoot: (Offset) -> Offset?,
    onMove: (Offset) -> Unit,
): Offset? {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == pointer } ?: continue
        val position = inRoot(change.position)
        position?.let(onMove)
        if (!change.pressed) return position
    }
}

/** Fills up around the button as the recording does. */
private fun Modifier.limitRing(
    recording: HeldRecording,
    color: Color,
    ringStrength: State<Float>
): Modifier = drawBehind {
    val strength = ringStrength.value
    if (strength == 0f) return@drawBehind
    val width = LimitRingWidth.toPx()
    val diameter = LimitRingSize.toPx() - width
    val arc = Size(diameter, diameter)
    val corner = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
    drawArc(color.copy(alpha = 0.2f * strength), 0f, 360f, false, corner, arc, style = Stroke(width))
    drawArc(
        color.copy(alpha = strength), -90f, 360f * recording.usedUp, false, corner, arc,
        style = Stroke(width, cap = StrokeCap.Round)
    )
}

/** The button's gesture is invisible to screen readers, so the tap is declared here too. */
private fun Modifier.opensWalkieTalkie(onOpen: (() -> Unit)?, label: String): Modifier =
    semantics(mergeDescendants = true) {
        if (onOpen != null) {
            role = Role.Button
            onClick(label = label) {
                onOpen()
                true
            }
        }
    }
