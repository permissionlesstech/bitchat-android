package com.bitchat.watch.ui.chat

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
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
 * it ([hoveringCancel]), it snaps into a hollow button with a red cross and a bouncy spring;
 * lifting the finger there cancels the recording, dragging back out returns to send mode.
 *
 * Opened by a tap, the same view waits with the microphone off. The big button then starts and
 * sends, and a cross takes the place of the slide hint.
 */
@Composable
fun VoiceRecordOverlay(
    voice: VoiceNoteController,
    hoveringCancel: Boolean,
    proximity: Float,
    magnetPull: Offset,
    onCancelBounds: (Rect) -> Unit,
) {
    // Closing resets all of these before the overlay has faded. It leaves as it was at that
    // moment, and starts over once it is gone.
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = voice.isOpen
    val pose = remember { RecordPose() }
    if (voice.isHolding) pose.set(voice.phase, hoveringCancel, proximity, magnetPull)
    else if (voice.isOpen || (visibility.isIdle && !visibility.currentState)) {
        pose.set(voice.phase, false, 0f, Offset.Zero)
    }
    BackHandler(enabled = voice.isOpen, onBack = voice::cancel)
    if (voice.phase == VoiceRecordPhase.HANDS_FREE) {
        // No finger keeps the display awake now.
        val view = LocalView.current
        DisposableEffect(view) {
            val previous = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = previous }
        }
    }
    VoiceRecordPane(
        voice, visibility, pose.phase, pose.hovering, pose.proximity, pose.pull, onCancelBounds
    )
}

/** What [VoiceRecordOverlay] shows: how it records, and the finger's part in it. */
private class RecordPose {
    var phase = VoiceRecordPhase.CLOSED
        private set
    var hovering = false
        private set
    var proximity = 0f
        private set
    var pull = Offset.Zero
        private set

    fun set(phase: VoiceRecordPhase, hovering: Boolean, proximity: Float, pull: Offset) {
        this.phase = phase
        this.hovering = hovering
        this.proximity = proximity
        this.pull = pull
    }
}

/** Open without a finger on it: taps start and send. */
private val VoiceRecordPhase.isTapped: Boolean
    get() = this == VoiceRecordPhase.READY || this == VoiceRecordPhase.HANDS_FREE

/** What stands on the big button. */
private enum class RecordGlyph(val description: String?) {
    HOLD(null),
    CANCEL("Cancel recording"),
    START("Start recording"),
    SEND("Send"),
}

@Composable
private fun VoiceRecordPane(
    voice: VoiceNoteController,
    visibility: MutableTransitionState<Boolean>,
    phase: VoiceRecordPhase,
    hoveringCancel: Boolean,
    proximity: Float,
    magnetPull: Offset,
    onCancelBounds: (Rect) -> Unit,
) {
    val palette = LocalPaperPalette.current
    val isReady = phase == VoiceRecordPhase.READY
    val isTapped = phase.isTapped
    val cancelMorph = animateCancelMorph(phase, hoveringCancel, proximity, magnetPull)
    val waveColor by animateColorAsState(
        targetValue = if (hoveringCancel || isReady) palette.inkFaint else palette.ink,
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "cancelWave",
    )
    // isLive drops as soon as recording stops; hold the label through the fade-out.
    var showLive by remember { mutableStateOf(false) }
    LaunchedEffect(voice.recording, voice.isLive) { if (voice.recording) showLive = voice.isLive }
    // The 10 s budget runs around the display edge, the Wear idiom for a countdown; it warms
    // to amber over the last seconds so the cap never arrives as a surprise.
    // Amplitude polls land every ~80 ms; easing between them keeps the sweep continuous.
    val budget by animateFloatAsState(
        targetValue = if (phase == VoiceRecordPhase.CLOSED) 0f else (voice.elapsedMs / MAX_VOICE_NOTE_MS.toFloat()).coerceIn(0f, 1f),
        animationSpec = tween(AMPLITUDE_POLL_EASE_MS, easing = LinearEasing),
        label = "voiceBudget",
    )
    val ringColor by animateColorAsState(
        targetValue = when {
            hoveringCancel -> palette.inkFaint
            budget >= 0.8f -> palette.accentOrange
            else -> palette.accentRed
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "voiceBudgetRing",
    )
    val slideHintAlpha by animateFloatAsState(
        targetValue = if (hoveringCancel || isTapped) 0f else 1f,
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
            modifier = Modifier
                .fillMaxSize()
                // Keeps touches from the chat below. A finger that is already down is not affected.
                .then(if (voice.isOpen) Modifier.pointerInput(Unit) { } else Modifier)
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            BudgetRing(budget = { budget }, color = { ringColor })
            val side =
                if (LocalConfiguration.current.isScreenRound) {
                    roundContentSide(maxWidth.value, maxHeight.value).dp
                } else {
                    minOf(maxWidth, maxHeight) - 40.dp
                }
            Column(
                modifier = Modifier.size(side),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Text gets its natural height first. The decorative waveform and cancel icon
                // share the remaining room instead of pushing instructions off the display.
                RecordButton(
                    voice = voice,
                    phase = phase,
                    hoveringCancel = hoveringCancel,
                    proximity = proximity,
                    morph = cancelMorph,
                    onBounds = onCancelBounds,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                WaveformBars(
                    samples = voice.liveSamples,
                    progress = 1f,
                    activeColor = waveColor,
                    inactiveColor = waveColor,
                    modifier = Modifier.fillMaxWidth(0.8f).height(14.dp),
                )
                RecordingLabels(
                    voice = voice,
                    phase = phase,
                    showLive = showLive && !isReady,
                    hoveringCancel = hoveringCancel,
                    slideHintAlpha = { slideHintAlpha },
                )
            }
            // Where the slide hint was, so that nothing else moves.
            AnimatedVisibility(
                visible = isTapped,
                modifier = Modifier.offset(y = minOf(side / 2, maxHeight / 2 - 24.dp)),
                enter = fadeIn(wearTween(BitchatMotion.STANDARD_MS)),
                exit = fadeOut(wearTween(BitchatMotion.QUICK_MS)),
            ) {
                CloseRecordingButton(voice)
            }
        }
    }
}

/** Closes a view opened by a tap, which no lifted finger closes. */
@Composable
private fun CloseRecordingButton(voice: VoiceNoteController) {
    Box(
        Modifier
            .size(ActionButtonSize)
            .clip(CircleShape)
            .clickable(
                enabled = voice.isOpen,
                role = Role.Button,
                onClick = voice::cancel,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = PaperIcons.Close,
            contentDescription = "Cancel",
            tint = LocalPaperPalette.current.inkMuted,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** How much of the longest recording is used up, drawn around the edge of the display. */
@Composable
private fun BudgetRing(budget: () -> Float, color: () -> Color) {
    val trackColor = LocalPaperPalette.current.hairline
    Canvas(Modifier.fillMaxSize().padding(4.dp)) {
        val stroke = 4.dp.toPx()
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

/** The running animations of [RecordButton], which go on while the overlay is hidden. */
private class CancelMorph(scale: State<Float>, pull: State<Offset>, color: State<Color>) {
    val scale by scale
    val pull by pull
    val color by color
}

/**
 * The cancel morph, choreographed for feel:
 * - recording is red, as everywhere, so cancelling cannot be told by that color. It takes the red
 *   away instead: the disc empties around a large cross and the ring and waveform fade to grey
 * - the button leans toward the approaching finger (magnetic pull), chasing it with a
 *   smooth spring so it lags and settles naturally, and gets a halo that thickens
 * - scale blooms with a soft bounce on activation, without rotation or wobble
 */
@Composable
private fun animateCancelMorph(
    phase: VoiceRecordPhase,
    hoveringCancel: Boolean,
    proximity: Float,
    magnetPull: Offset,
): CancelMorph {
    val palette = LocalPaperPalette.current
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
    val color = animateColorAsState(
        targetValue = when {
            hoveringCancel -> palette.sunken
            // Also while hidden, so that opening it does not flash red.
            phase == VoiceRecordPhase.READY || phase == VoiceRecordPhase.CLOSED -> palette.card
            else -> palette.accentRed
        },
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "cancelFill",
    )
    return remember(scale, pull, color) { CancelMorph(scale, pull, color) }
}

/**
 * The mic button, as large as the room left for it allows. It turns into the way to cancel while a
 * finger holds; without one, taps on it start and send.
 */
@Composable
private fun RecordButton(
    voice: VoiceNoteController,
    phase: VoiceRecordPhase,
    hoveringCancel: Boolean,
    proximity: Float,
    morph: CancelMorph,
    onBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    val haloColor = palette.inkMuted.copy(alpha = proximity)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    BoxWithConstraints(
        modifier.then(
            if (!phase.isTapped) Modifier
            else Modifier.clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = voice.isOpen,
                role = Role.Button,
                onClick = voice::tap,
            )
        ),
        contentAlignment = Alignment.Center,
    ) {
        val iconSize = minOf(52.dp, maxHeight / 1.32f, maxWidth / 1.32f)
        Box(
            modifier = Modifier
                .onGloballyPositioned { coords ->
                    onBounds(Rect(coords.localToRoot(Offset.Zero), coords.size.toSize()))
                }
                .size(iconSize)
                .pressScale(pressed)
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
                targetState = when {
                    hoveringCancel -> RecordGlyph.CANCEL
                    phase == VoiceRecordPhase.READY -> RecordGlyph.START
                    phase.isTapped -> RecordGlyph.SEND
                    else -> RecordGlyph.HOLD
                },
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                label = "cancelIcon",
            ) { glyph ->
                Icon(
                    imageVector = when (glyph) {
                        RecordGlyph.CANCEL -> PaperIcons.Close
                        RecordGlyph.SEND -> PaperIcons.ArrowUp
                        else -> PaperIcons.Mic
                    },
                    contentDescription = glyph.description,
                    tint = when (glyph) {
                        RecordGlyph.CANCEL -> palette.accentRed
                        RecordGlyph.START -> palette.ink
                        else -> palette.onAccentRed
                    },
                    modifier = Modifier.size(
                        iconSize * if (glyph == RecordGlyph.CANCEL) 0.7f else 0.5f
                    ),
                )
            }
        }
    }
}

/** The time gone, and what lifting the finger or a tap does now. */
@Composable
private fun RecordingLabels(
    voice: VoiceNoteController,
    phase: VoiceRecordPhase,
    showLive: Boolean,
    hoveringCancel: Boolean,
    slideHintAlpha: () -> Float,
) {
    val palette = LocalPaperPalette.current
    val isReady = phase == VoiceRecordPhase.READY
    val isTapped = phase.isTapped
    Text(
        text = (if (showLive) "LIVE " else "") +
            "%d:%02d".format(voice.elapsedMs / 1000 / 60, voice.elapsedMs / 1000 % 60),
        style = ChatVisualTokens.MonoValueStyle.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
        ),
        textAlign = TextAlign.Center,
        color =
            if (isReady) palette.inkFaint
            else if (showLive) palette.accentOrange
            else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
    )
    val colors = MaterialTheme.colorScheme
    val action = when {
        hoveringCancel -> "Lift to cancel" to colors.onSurface
        isReady && voice.micUnavailable -> "Mic unavailable" to colors.error
        isReady -> "Tap to record" to colors.onSurface
        isTapped -> "Tap to send" to colors.onSurface
        else -> "Lift to send" to colors.onSurfaceVariant
    }
    WearSwap(
        action,
        Modifier
            .fillMaxWidth()
            // One text that changes is read out; two that fade are not.
            .clearAndSetSemantics {
                contentDescription = action.first
                liveRegion = LiveRegionMode.Polite
            },
    ) { (text, color) ->
        Text(
            text = text,
            style = ChatVisualTokens.SystemActionStyle.copy(fontSize = 13.sp),
            color = color,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
    // Without this line the cancel gesture is invisible until discovered by luck.
    Text(
        text = "Slide up to cancel",
        style = ChatVisualTokens.HintStyle,
        color = palette.inkFaint,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isTapped) Modifier.clearAndSetSemantics { } else Modifier)
            .graphicsLayer { alpha = slideHintAlpha() },
    )
}
