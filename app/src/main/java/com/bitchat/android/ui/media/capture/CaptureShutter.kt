package com.bitchat.android.ui.media.capture

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.animatePaperColorAsState

internal enum class CameraMode { PHOTO, VIDEO }

internal enum class CapturePhase { IDLE, STARTING, RUNNING, FINISHING, PROCESSING, CAPTURING_PHOTO, REVIEW }

/** Whether the current recording follows the finger (hold-to-record) or runs hands-free. */
internal enum class HoldState { NONE, HOLDING, LOCKED }

internal enum class ShutterGesture { TAP, HOLD_START, HOLD_LOCK, HOLD_RELEASE }

internal enum class ShutterAction { NONE, TAKE_PHOTO, START_VIDEO, START_HOLD, STOP_VIDEO, LOCK }

/**
 * The shutter's whole grammar in one place.
 *
 * Photo mode: tap snaps a photo; holding records video while the finger stays down, and sliding
 * toward the lock keeps it recording hands-free. Video mode: any press toggles recording.
 * While recording, a tap (or a fresh press) stops.
 */
internal fun resolveShutterAction(
    mode: CameraMode,
    phase: CapturePhase,
    hold: HoldState,
    gesture: ShutterGesture,
    videoEnabled: Boolean
): ShutterAction = when (gesture) {
    ShutterGesture.TAP -> when (phase) {
        CapturePhase.IDLE -> when {
            mode == CameraMode.PHOTO -> ShutterAction.TAKE_PHOTO
            videoEnabled -> ShutterAction.START_VIDEO
            else -> ShutterAction.NONE
        }
        CapturePhase.STARTING, CapturePhase.RUNNING -> ShutterAction.STOP_VIDEO
        else -> ShutterAction.NONE
    }
    ShutterGesture.HOLD_START -> when (phase) {
        CapturePhase.IDLE -> when {
            !videoEnabled -> if (mode == CameraMode.PHOTO) ShutterAction.TAKE_PHOTO else ShutterAction.NONE
            mode == CameraMode.PHOTO -> ShutterAction.START_HOLD
            else -> ShutterAction.START_VIDEO
        }
        CapturePhase.STARTING, CapturePhase.RUNNING -> ShutterAction.STOP_VIDEO
        else -> ShutterAction.NONE
    }
    ShutterGesture.HOLD_LOCK -> if (hold == HoldState.HOLDING) ShutterAction.LOCK else ShutterAction.NONE
    ShutterGesture.HOLD_RELEASE -> if (hold == HoldState.HOLDING) ShutterAction.STOP_VIDEO else ShutterAction.NONE
}

internal const val SHUTTER_HOLD_TIMEOUT_MS = 320L

/**
 * Photo: a white disc. Video: a red disc (labelled LIVE when it will stream). Recording: a red
 * stop square, or — while held — a red disc that follows the finger toward the lock. Without a
 * camera it is dimmed and does nothing.
 */
@Composable
internal fun CaptureShutter(
    mode: CameraMode,
    phase: CapturePhase,
    hold: HoldState,
    liveLabel: String?,
    clipProgress: Float,
    lockDistancePx: Float,
    contentDescription: String,
    onGesture: (ShutterGesture) -> Unit,
    onHoldDrag: (Float) -> Unit,
    modifier: Modifier = Modifier,
    /** False while there is no camera to take a picture with. */
    hasCamera: Boolean = true
) {
    val palette = LocalPaperPalette.current
    val latestGesture by rememberUpdatedState(onGesture)
    val latestDrag by rememberUpdatedState(onHoldDrag)
    val latestLock by rememberUpdatedState(lockDistancePx)
    // The lock sits at the row's end, which is the left edge in right-to-left layouts.
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val latestDirection by rememberUpdatedState(direction)
    var pressed by remember { mutableStateOf(false) }
    var dragPx by remember { mutableStateOf(0f) }

    val recording = phase == CapturePhase.RUNNING || phase == CapturePhase.STARTING
    val holding = recording && hold == HoldState.HOLDING
    val stopShape = recording && !holding
    val photoIdle = mode == CameraMode.PHOTO && !recording

    val innerSize by animateDpAsState(
        targetValue = when {
            stopShape -> 30.dp
            holding -> 58.dp
            pressed -> 56.dp
            else -> 64.dp
        },
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 700f),
        label = "shutterInner"
    )
    val corner by animateDpAsState(
        targetValue = if (stopShape) 9.dp else 32.dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 700f),
        label = "shutterCorner"
    )
    val innerColor by animatePaperColorAsState(
        targetValue = if (photoIdle) ViewerContent else palette.accentRed,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "shutterColor"
    )
    val ringScale by animateFloatAsState(
        targetValue = if (holding) 1.18f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f),
        label = "shutterRing"
    )
    val starting = phase == CapturePhase.STARTING
    val enabled = hasCamera && (phase == CapturePhase.IDLE || recording)
    val presence by animateFloatAsState(
        targetValue = if (hasCamera) 1f else 0.3f,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "shutterPresence"
    )
    val thumbOffset = if (holding) dragPx.coerceIn(0f, lockDistancePx) * direction else 0f

    Box(
        modifier = modifier
            .size(84.dp)
            .graphicsLayer { alpha = presence }
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
                if (hasCamera) onClick { latestGesture(ShutterGesture.TAP); true } else disabled()
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pressed = true
                    var canceled = false
                    val up = withTimeoutOrNull(SHUTTER_HOLD_TIMEOUT_MS) {
                        waitForUpOrCancellation().also { if (it == null) canceled = true }
                    }
                    if (up != null) {
                        pressed = false
                        up.consume()
                        latestGesture(ShutterGesture.TAP)
                        return@awaitEachGesture
                    }
                    if (canceled) {
                        pressed = false
                        return@awaitEachGesture
                    }
                    latestGesture(ShutterGesture.HOLD_START)
                    var lockSent = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        val dx = ((change.position.x - down.position.x) * latestDirection).coerceAtLeast(0f)
                        dragPx = dx
                        latestDrag((dx / latestLock).coerceIn(0f, 1f))
                        if (!lockSent && dx >= latestLock) {
                            lockSent = true
                            latestGesture(ShutterGesture.HOLD_LOCK)
                        }
                        change.consume()
                    }
                    pressed = false
                    dragPx = 0f
                    latestDrag(0f)
                    latestGesture(ShutterGesture.HOLD_RELEASE)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .size(84.dp)
                .graphicsLayer { scaleX = ringScale; scaleY = ringScale }
        ) {
            val stroke = 4.dp.toPx()
            val inset = stroke / 2 + 2.dp.toPx()
            drawCircle(
                color = if (holding) ViewerContent.copy(alpha = 0.55f) else ViewerContent,
                radius = size.minDimension / 2 - inset,
                style = Stroke(width = stroke)
            )
            val arcTopLeft = Offset(inset, inset)
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            if (!starting && clipProgress > 0f) {
                drawArc(
                    color = palette.accentRed,
                    startAngle = -90f,
                    sweepAngle = 360f * clipProgress.coerceIn(0f, 1f),
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
        }
        if (starting) StartingSpinner(Modifier.graphicsLayer { scaleX = ringScale; scaleY = ringScale })
        Box(
            modifier = Modifier
                .graphicsLayer { translationX = thumbOffset }
                .size(innerSize)
                .clip(RoundedCornerShape(corner))
                .background(innerColor),
            contentAlignment = Alignment.Center
        ) {
            if (liveLabel != null && mode == CameraMode.VIDEO && !recording) {
                Text(
                    text = liveLabel,
                    style = PaperType.monoSection,
                    color = palette.onAccentRed
                )
            }
        }
    }
}

/** Where a held recording can be dropped to keep it running; fills as the finger approaches. */
@Composable
internal fun HoldLockTarget(progress: Float, locked: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val fill by animateFloatAsState(
        targetValue = if (locked) 1f else progress,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 900f),
        label = "lockFill"
    )
    Box(
        modifier = modifier
            // Rests a little inside its 52dp slot and grows to fill it: the slot crossfades
            // through an alpha layer, which would clip anything drawn past its bounds.
            .size(46.dp)
            .graphicsLayer {
                val s = 1f + 0.13f * fill
                scaleX = s
                scaleY = s
            }
            .clip(CircleShape)
            .background(ViewerContent.copy(alpha = 0.14f + 0.86f * fill)),
        contentAlignment = Alignment.Center
    ) { content() }
}

/** A short red arc chasing around the ring while the encoder and mesh link warm up. */
@Composable
private fun StartingSpinner(modifier: Modifier = Modifier) {
    val red = LocalPaperPalette.current.accentRed
    val spinner = rememberInfiniteTransition(label = "shutterSpinner")
    val spin = spinner.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "shutterSpin"
    )
    Canvas(modifier = modifier.size(84.dp)) {
        val stroke = 4.dp.toPx()
        val inset = stroke / 2 + 2.dp.toPx()
        drawArc(
            color = red,
            startAngle = spin.value - 90f,
            sweepAngle = 80f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2, size.height - inset * 2),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
    }
}
