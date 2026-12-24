package com.bitchat.watch.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.media.WaveformBars
import com.bitchat.watch.ui.roundContentSide
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.wearTween

private const val AMPLITUDE_POLL_EASE_MS = 100

/**
 * Full-screen push-to-talk overlay: fades in over the chat with a live waveform, elapsed time,
 * and a release hint. Rendered as a sibling of the screen content (NOT inside the edgeButton
 * slot, which would clip it to the slot bounds).
 *
 * The big mic button doubles as the slide-to-cancel target: when the user's finger approaches
 * it ([hoveringCancel]), it snaps into a red cancel button with a bouncy spring; lifting the
 * finger there cancels the recording, dragging back out returns to send mode.
 */
@Composable
fun VoiceRecordOverlay(
    voice: VoiceNoteController,
    hoveringCancel: Boolean,
    proximity: Float,
    magnetPull: Offset,
    onCancelBounds: (Rect) -> Unit,
) {
    // Lifting the finger resets all three before the overlay has faded. It leaves as it was at
    // that moment, and starts over once it is gone.
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = voice.recording
    val pose = remember { CancelPose() }
    if (voice.recording) pose.set(hoveringCancel, proximity, magnetPull)
    else if (visibility.isIdle && !visibility.currentState) pose.set(false, 0f, Offset.Zero)
    VoiceRecordPane(voice, visibility, pose.hovering, pose.proximity, pose.pull, onCancelBounds)
}

/** The finger's part in what [VoiceRecordOverlay] shows. */
private class CancelPose {
    var hovering = false
        private set
    var proximity = 0f
        private set
    var pull = Offset.Zero
        private set

    fun set(hovering: Boolean, proximity: Float, pull: Offset) {
        this.hovering = hovering
        this.proximity = proximity
        this.pull = pull
    }
}

@Composable
private fun VoiceRecordPane(
    voice: VoiceNoteController,
    visibility: MutableTransitionState<Boolean>,
    hoveringCancel: Boolean,
    proximity: Float,
    magnetPull: Offset,
    onCancelBounds: (Rect) -> Unit,
) {
    val palette = LocalBitchatPalette.current
    val cancelMorph = animateCancelMorph(hoveringCancel, proximity, magnetPull)
    // isLive drops as soon as recording stops; hold the label through the fade-out.
    var showLive by remember { mutableStateOf(false) }
    LaunchedEffect(voice.recording, voice.isLive) { if (voice.recording) showLive = voice.isLive }
    // The 10 s budget runs around the display edge, the Wear idiom for a countdown; it warms
    // to amber over the last seconds so the cap never arrives as a surprise.
    // Amplitude polls land every ~80 ms; easing between them keeps the sweep continuous.
    val budget by animateFloatAsState(
        targetValue = (voice.elapsedMs / MAX_VOICE_NOTE_MS.toFloat()).coerceIn(0f, 1f),
        animationSpec = tween(AMPLITUDE_POLL_EASE_MS, easing = LinearEasing),
        label = "voiceBudget",
    )
    val ringColor by animateColorAsState(
        targetValue = when {
            hoveringCancel -> MaterialTheme.colorScheme.error
            budget >= 0.8f -> palette.accentOrange
            else -> MaterialTheme.colorScheme.primary
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "voiceBudgetRing",
    )
    val slideHintAlpha by animateFloatAsState(
        targetValue = if (hoveringCancel) 0f else 1f,
        animationSpec = wearTween(BitchatMotion.QUICK_MS),
        label = "slideHint",
    )
    AnimatedVisibility(
        visibleState = visibility,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
            scaleIn(tween(BitchatMotion.EMPHASIZED_MS), initialScale = 0.96f),
        exit = fadeOut(tween(BitchatMotion.STANDARD_MS)),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            BudgetRing(budget = { budget }, color = { ringColor })
            val side =
                if (LocalConfiguration.current.isScreenRound) {
                    roundContentSide(maxWidth.value, maxHeight.value).dp
                } else {
                    minOf(maxWidth, maxHeight) - 24.dp
                }
            Column(
                modifier = Modifier.size(side),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Text gets its natural height first. The decorative waveform and cancel icon
                // share the remaining room instead of pushing instructions off the display.
                CancelTarget(
                    hoveringCancel = hoveringCancel,
                    proximity = proximity,
                    morph = cancelMorph,
                    onBounds = onCancelBounds,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                WaveformBars(
                    samples = voice.liveSamples,
                    progress = 1f,
                    activeColor = MaterialTheme.colorScheme.primary,
                    inactiveColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth(0.8f).height(14.dp),
                )
                RecordingLabels(
                    elapsedMs = voice.elapsedMs,
                    showLive = showLive,
                    hoveringCancel = hoveringCancel,
                    slideHintAlpha = { slideHintAlpha },
                )
            }
        }
    }
}

/** How much of the longest recording is used up, drawn around the edge of the display. */
@Composable
private fun BudgetRing(budget: () -> Float, color: () -> Color) {
    val trackColor = LocalBitchatPalette.current.inputButton
    Canvas(Modifier.fillMaxSize().padding(4.dp)) {
        val stroke = 5.dp.toPx()
        val inset = stroke / 2
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(inset, inset)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(stroke),
        )
        if (budget() > 0f) {
            drawArc(
                color = color(),
                startAngle = -90f,
                sweepAngle = 360f * budget(),
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
    }
}

/** The running animations of [CancelTarget], which go on while the overlay is hidden. */
private class CancelMorph(scale: State<Float>, pull: State<Offset>, color: State<Color>) {
    val scale by scale
    val pull by pull
    val color by color
}

/**
 * The cancel morph, choreographed for feel:
 * - color flows green→red CONTINUOUSLY as the finger approaches (finger-driven, so it
 *   is perfectly fluid), completing to full red on activation
 * - the button leans toward the approaching finger (magnetic pull), chasing it with a
 *   smooth spring so it lags and settles naturally
 * - scale blooms with a soft bounce on activation — no rotation, no wobble
 */
@Composable
private fun animateCancelMorph(hoveringCancel: Boolean, proximity: Float, magnetPull: Offset): CancelMorph {
    val scale = animateFloatAsState(
        targetValue = if (hoveringCancel) 1.32f else 1f + 0.1f * proximity,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "cancelSnap",
    )
    val pull = animateOffsetAsState(
        targetValue = magnetPull,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "magnetPull",
    )
    // Green and red blend through olive, so the fill switches cleanly on activation and the
    // approach is told by a red halo that thickens as the finger nears.
    val color = animateColorAsState(
        targetValue =
            if (hoveringCancel) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.primary,
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "cancelFill",
    )
    return remember(scale, pull, color) { CancelMorph(scale, pull, color) }
}

/** The mic button that turns into the way to cancel, as large as the room left for it allows. */
@Composable
private fun CancelTarget(
    hoveringCancel: Boolean,
    proximity: Float,
    morph: CancelMorph,
    onBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haloColor = MaterialTheme.colorScheme.error.copy(alpha = proximity)
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val iconSize = minOf(52.dp, maxHeight / 1.32f, maxWidth / 1.32f)
        Box(
            modifier = Modifier
                .onGloballyPositioned { coords ->
                    onBounds(Rect(coords.localToRoot(Offset.Zero), coords.size.toSize()))
                }
                .size(iconSize)
                .graphicsLayer {
                    translationX = morph.pull.x
                    translationY = morph.pull.y
                    scaleX = morph.scale
                    scaleY = morph.scale
                }
                .border(
                    width = (4f * proximity).dp,
                    color = haloColor,
                    shape = CircleShape,
                )
                .padding((4f * proximity).dp)
                .clip(CircleShape)
                .background(morph.color),
            contentAlignment = Alignment.Center,
        ) {
            Crossfade(
                targetState = hoveringCancel,
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                label = "cancelIcon",
            ) { cancel ->
                Icon(
                    imageVector = if (cancel) Icons.Filled.Close else Icons.Filled.Mic,
                    contentDescription = if (cancel) "Cancel recording" else null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(iconSize / 2),
                )
            }
        }
    }
}

/** The time gone, and what lifting the finger does now. */
@Composable
private fun RecordingLabels(
    elapsedMs: Long,
    showLive: Boolean,
    hoveringCancel: Boolean,
    slideHintAlpha: () -> Float,
) {
    val palette = LocalBitchatPalette.current
    Text(
        text = (if (showLive) "LIVE " else "") +
            "%d:%02d".format(elapsedMs / 1000 / 60, elapsedMs / 1000 % 60),
        style = ChatVisualTokens.SenderStyle,
        textAlign = TextAlign.Center,
        color =
            if (showLive) palette.accentOrange
            else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
    )
    WearSwap(hoveringCancel, Modifier.fillMaxWidth()) { cancel ->
        Text(
            text = if (cancel) "Lift to cancel" else "Lift to send",
            style = ChatVisualTokens.SystemActionStyle,
            color =
                if (cancel) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
    // Without this line the cancel gesture is invisible until discovered by luck.
    Text(
        text = "Slide up to cancel",
        style = ChatVisualTokens.TimestampStyle,
        color = palette.textTertiary,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = slideHintAlpha() },
    )
}
