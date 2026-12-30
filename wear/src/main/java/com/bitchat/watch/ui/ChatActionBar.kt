package com.bitchat.watch.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.ripple
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.watch.ui.media.WaveformBars
import com.bitchat.watch.ui.theme.ChatVisualTokens

/**
 * Native Wear bottom action bar (designed for the ScreenScaffold `edgeButton` slot): a keyboard
 * button that opens the text input screen, and a mic button — hold it to record and release to
 * send, or tap it to open the recording view and start from there. Recording state lives in
 * [VoiceNoteController], hoisted at screen level so [VoiceRecordOverlay] can render full-screen
 * outside this slot.
 */
@Composable
fun ChatActionBar(
    onKeyboard: () -> Unit,
    voice: VoiceNoteController,
    busyTalker: String? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) voice.open() } // The finger that asked is long gone.
    fun canRecord() = ContextCompat.checkSelfPermission(
        context, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    // Someone else holding the public channel tints the mic amber; recording fills it red.
    val micContainer by animateColorAsState(
        targetValue = when {
            voice.recording -> MaterialTheme.colorScheme.error
            busyTalker != null -> palette.accentOrange.copy(alpha = 0.28f)
            else -> palette.card
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "micContainer"
    )
    val micTint by animateColorAsState(
        targetValue = when {
            voice.recording -> MaterialTheme.colorScheme.onError
            busyTalker != null -> palette.accentOrange
            else -> MaterialTheme.colorScheme.primary
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "micTint"
    )
    var micPressed by remember { mutableStateOf(false) }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoundActionButton(onClick = onKeyboard, container = palette.card) {
            Icon(
                imageVector = PaperIcons.Keyboard,
                contentDescription = "Type message",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(ActionIconSize)
            )
        }
        Box(
            modifier = Modifier
                .size(ActionButtonSize)
                .pressScale(micPressed)
                .clip(CircleShape)
                .background(micContainer)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    // Screen readers cannot hold.
                    onClick {
                        if (canRecord()) voice.open()
                        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        true
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            micPressed = true
                            if (canRecord()) {
                                voice.press()
                            } else {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                            // Only a clean release stops here. If the scroll parent steals
                            // the pointer mid-drag (cancel), keep recording — the
                            // screen-level release watcher in ChatScaffold stops when the
                            // finger actually lifts, anywhere on the screen.
                            val released = tryAwaitRelease()
                            micPressed = false
                            if (released) {
                                voice.release(isTap = true)
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Mic,
                contentDescription = "Record voice message",
                tint = micTint,
                modifier = Modifier.size(ActionIconSize)
            )
        }
    }
}

private const val AMPLITUDE_POLL_EASE_MS = 100
internal val ActionButtonSize = 48.dp
internal val ActionIconSize = 22.dp

/** Round 48dp action in the chat's visual language, with a soft press-down. */
@Composable
internal fun RoundActionButton(
    onClick: () -> Unit,
    container: Color,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .size(ActionButtonSize)
            .pressScale(pressed)
            .clip(CircleShape)
            .background(container)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/** Buttons sink slightly under the finger and spring back on release. */
@Composable
internal fun Modifier.pressScale(pressed: Boolean): Modifier {
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "pressScale"
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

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
    onCancelBounds: (androidx.compose.ui.geometry.Rect) -> Unit,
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
    onCancelBounds: (androidx.compose.ui.geometry.Rect) -> Unit,
) {
    val palette = LocalPaperPalette.current
    val isReady = phase == VoiceRecordPhase.READY
    val isTapped = isReady || phase == VoiceRecordPhase.HANDS_FREE
    // Recording is red, as everywhere, so cancelling cannot be told by that color. It takes the red
    // away instead: the disc empties around a large cross and the ring and waveform fade to grey.
    // - the button leans toward the approaching finger (magnetic pull), chasing it with a
    //   smooth spring so it lags and settles naturally, and gets a halo that thickens
    // - scale blooms with a soft bounce on activation, without rotation or wobble
    val cancelScale by
        androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (hoveringCancel) 1.32f else 1f + 0.1f * proximity,
            animationSpec =
                androidx.compose.animation.core.spring(
                    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                    stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                ),
            label = "cancelSnap",
        )
    val pull by
        androidx.compose.animation.core.animateOffsetAsState(
            targetValue = magnetPull,
            animationSpec =
                androidx.compose.animation.core.spring(
                    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                    stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                ),
            label = "magnetPull",
        )
    val discColor by animateColorAsState(
        targetValue = when {
            hoveringCancel -> palette.sunken
            // Also while hidden, so that opening it does not flash red.
            isReady || phase == VoiceRecordPhase.CLOSED -> palette.card
            else -> palette.accentRed
        },
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "cancelFill",
    )
    val waveColor by animateColorAsState(
        targetValue = if (hoveringCancel || isReady) palette.inkFaint else palette.ink,
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "cancelWave",
    )
    val haloColor = palette.inkMuted.copy(alpha = proximity)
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
            val trackColor = palette.hairline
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
                if (budget > 0f) {
                    drawArc(
                        color = ringColor,
                        startAngle = -90f,
                        sweepAngle = 360f * budget,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
            }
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
                val interactionSource = remember { MutableInteractionSource() }
                val pressed by interactionSource.collectIsPressedAsState()
                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(
                            if (!isTapped) Modifier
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
                        modifier =
                            Modifier.onGloballyPositioned { coords ->
                                    onCancelBounds(
                                        androidx.compose.ui.geometry.Rect(
                                            coords.localToRoot(
                                                androidx.compose.ui.geometry.Offset.Zero
                                            ),
                                            coords.size.toSize(),
                                        )
                                    )
                                }
                                .size(iconSize)
                                .pressScale(pressed)
                                .graphicsLayer {
                                    translationX = pull.x
                                    translationY = pull.y
                                    scaleX = cancelScale
                                    scaleY = cancelScale
                                }
                                .border(
                                    width = (4f * proximity).dp,
                                    color = haloColor,
                                    shape = CircleShape,
                                )
                                .padding((4f * proximity).dp)
                                .clip(CircleShape)
                                .background(discColor),
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.animation.Crossfade(
                            targetState = when {
                                hoveringCancel -> RecordGlyph.CANCEL
                                isReady -> RecordGlyph.START
                                isTapped -> RecordGlyph.SEND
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
                WaveformBars(
                    samples = voice.liveSamples,
                    progress = 1f,
                    activeColor = waveColor,
                    inactiveColor = waveColor,
                    modifier = Modifier.fillMaxWidth(0.8f).height(14.dp),
                )
                Text(
                    text =
                        (if (showLive && !isReady) "LIVE " else "") +
                            "%d:%02d".format(
                                voice.elapsedMs / 1000 / 60,
                                voice.elapsedMs / 1000 % 60,
                            ),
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
                        .graphicsLayer { alpha = slideHintAlpha },
                )
            }
            // Where the slide hint was, so that nothing else moves.
            AnimatedVisibility(
                visible = isTapped,
                modifier = Modifier.offset(y = minOf(side / 2, maxHeight / 2 - 24.dp)),
                enter = fadeIn(wearTween(BitchatMotion.STANDARD_MS)),
                exit = fadeOut(wearTween(BitchatMotion.QUICK_MS)),
            ) {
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
                        tint = palette.inkMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}
