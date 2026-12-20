package com.bitchat.android.ui.walkie

import android.Manifest
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatAvatar
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.PermissionStatus
import com.google.accompanist.permissions.rememberPermissionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/** Diameter of the talk pad itself. Big enough to find without looking. */
private val PadDiameter = 200.dp

/** The stage around the pad that the ripples draw into. */
private val PadStage = 300.dp

/** Size of the mic / speaker / check glyph on the pad. */
private val PadGlyphSize = 64.dp

/** Width of the ring that fills as a transmission approaches its cap. */
private val ProgressRingWidth = 5.dp

/** Space between the pad's edge and its progress ring. */
private val ProgressRingGap = 10.dp

/** The speaker's avatar on the pad while someone else is talking. */
private val SpeakerAvatarSize = 104.dp

/** How long an outcome ("sent", "canceled") stays on screen before the status returns. */
private const val OUTCOME_VISIBLE_MS = 1_400L

/** One full cycle of the idle "breathing" ring that invites a press. */
private const val BREATH_MS = 2_800

/** One cycle of the waves that travel out (talking) or in (listening). */
private const val WAVE_MS = 1_500

private enum class PadMode { IDLE, RECEIVING, ON_AIR, CANCEL_ARMED, SENDING }

/**
 * A dedicated push-to-talk screen for the conversation it was opened from.
 *
 * Hold the pad to talk: audio streams to listeners as it is spoken (when a live route exists)
 * and the finished note lands in the chat on release, exactly as from the composer's microphone.
 * Slide away from the pad before letting go to cancel. Incoming live voice in this conversation
 * plays aloud automatically, and the pad follows the voice that is playing.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun WalkieTalkieSheet(
    target: WalkieTarget,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit
) {
    BitchatBottomSheet(onDismissRequest = onDismiss) {
        WalkieTalkieContent(target = target, viewModel = viewModel, onDismiss = onDismiss)
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun WalkieTalkieContent(
    target: WalkieTarget,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current

    val liveVoice = remember(context) { LiveVoiceManager.getInstance(context) }
    val talkers by liveVoice.activeTalkers.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val sessionStates by viewModel.peerSessionStates.collectAsStateWithLifecycle()
    val liveVoiceEnabled = remember(context) { LiveVoicePreferences.isEnabled(context) }
    val canStreamLive = remember(target, connectedPeers, sessionStates) {
        viewModel.canStreamLiveVoice(target.peerIDOrNull)
    }
    val readiness = WalkieTalkieRules.readiness(liveVoiceEnabled, canStreamLive)
    val nearbyCount = connectedPeers.count { it != viewModel.myPeerID }
    val talker = WalkieTalkieRules.talkerFor(target, talkers)
    val talkerColor = talker?.let { colorForPeer(PeerIdentity.mesh(it.peerID), palette) }
    // Same "@name" the channel chip and the chat use; in a DM, the name the chip already shows.
    val talkerLabel = talker?.let {
        "@" + ((target as? WalkieTarget.Direct)?.displayName ?: it.nickname)
    }

    val micPermission = rememberPermissionState(Manifest.permission.RECORD_AUDIO)
    val scope = rememberCoroutineScope()
    val transmitter = remember(target) {
        WalkieTransmitter(
            scope = scope,
            recorderFactory = {
                viewModel.createVoiceRecorder(target.peerIDOrNull, null).asWalkieRecorder()
            },
            onSend = { path -> viewModel.sendVoiceNote(target.peerIDOrNull, null, path) }
        )
    }
    val transmitState by transmitter.state.collectAsStateWithLifecycle()
    var cancelArmed by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<WalkieOutcome?>(null) }

    // Never leave the microphone open behind a closed sheet.
    DisposableEffect(transmitter) {
        onDispose { transmitter.release(cancel = true) }
    }

    // Nor behind a backgrounded app or a locked screen: the sheet stays composed there, and a
    // screen-reader (tap-to-start) hold would otherwise keep recording until the cap sends it.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, transmitter) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) transmitter.release(cancel = true)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // A radio you are holding should not go dark mid-sentence.
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }

    // Outcome feedback: a haptic now, and a short-lived status line.
    val sentPulse = remember { Animatable(1f) }
    val shake = remember { Animatable(0f) }
    LaunchedEffect(transmitter) {
        transmitter.outcomes.collectLatest { result ->
            outcome = result
            when (result) {
                WalkieOutcome.SENT, WalkieOutcome.SENT_AT_LIMIT -> {
                    view.walkieHaptic(WalkieHaptic.SENT)
                    launch {
                        sentPulse.snapTo(0f)
                        sentPulse.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
                    }
                }
                WalkieOutcome.CANCELED -> view.walkieHaptic(WalkieHaptic.REJECT)
                WalkieOutcome.TOO_SHORT, WalkieOutcome.FAILED -> {
                    view.walkieHaptic(WalkieHaptic.REJECT)
                    launch {
                        shake.snapTo(0f)
                        shake.animateTo(
                            0f,
                            keyframes {
                                durationMillis = 360
                                -10f at 50
                                9f at 110
                                -6f at 180
                                4f at 250
                                -2f at 310
                            }
                        )
                    }
                }
            }
            delay(OUTCOME_VISIBLE_MS)
            outcome = null
        }
    }

    // Elapsed time drives the progress ring every frame, but the clock text only when it changes.
    var elapsedMs by remember { mutableLongStateOf(0L) }
    val onAir = transmitState as? WalkieTransmitState.OnAir
    LaunchedEffect(onAir?.startedAtMs) {
        if (onAir == null) return@LaunchedEffect
        view.walkieHaptic(WalkieHaptic.KEY_DOWN)
        while (isActive) {
            withFrameMillis { elapsedMs = System.currentTimeMillis() - onAir.startedAtMs }
        }
    }
    LaunchedEffect(transmitState) {
        if (transmitState == WalkieTransmitState.Idle) {
            cancelArmed = false
            elapsedMs = 0L
        }
    }

    val isLive = when (val state = transmitState) {
        is WalkieTransmitState.OnAir -> state.isLive
        is WalkieTransmitState.Sending -> state.isLive
        else -> false
    }
    val isTransmitting = transmitState != WalkieTransmitState.Idle
    val mode = when {
        transmitState is WalkieTransmitState.Sending -> PadMode.SENDING
        isTransmitting && cancelArmed -> PadMode.CANCEL_ARMED
        isTransmitting -> PadMode.ON_AIR
        talker != null -> PadMode.RECEIVING
        else -> PadMode.IDLE
    }
    // Derived so the screen recomposes once a second while on air, not once a frame.
    val elapsedSeconds by remember { derivedStateOf { elapsedMs / 1_000L } }
    val pastWarning by remember { derivedStateOf { WalkieTalkieRules.isNearLimit(elapsedMs) } }
    val nearLimit = mode == PadMode.ON_AIR && pastWarning
    // Green at rest and while a note goes out, red while the microphone is open (the "on air"
    // lamp), orange as the cap approaches, the speaker's own colour while listening.
    val accent = when (mode) {
        PadMode.CANCEL_ARMED -> colorScheme.error
        PadMode.RECEIVING -> talkerColor ?: colorScheme.primary
        PadMode.ON_AIR -> if (nearLimit) palette.accentOrange else colorScheme.error
        PadMode.IDLE, PadMode.SENDING -> colorScheme.primary
    }

    Column(modifier = Modifier.fillMaxSize()) {
        BitchatSheetTopBar(
            onClose = onDismiss,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    IconTile(
                        icon = ImageVector.vectorResource(R.drawable.ic_spec_walkie_talkie),
                        color = colorScheme.primary,
                        iconTint = colorScheme.onPrimary
                    )
                    BitchatSheetTitle(stringResource(R.string.walkie_title))
                }
            }
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(8.dp))
            ChannelChip(target = target, readiness = readiness, nearbyCount = nearbyCount)

            // Weighted below the pad more than above, so it sits in the upper-middle of the sheet,
            // close to the chip that names where the voice goes.
            Spacer(Modifier.weight(0.55f))

            WalkiePad(
                mode = mode,
                accent = accent,
                micLevel = transmitter.micLevel,
                playbackLevel = liveVoice.playbackLevel,
                progress = { WalkieTalkieRules.progress(elapsedMs) },
                sentPulse = { sentPulse.value },
                shakeOffset = { shake.value },
                showSentGlyph = outcome == WalkieOutcome.SENT || outcome == WalkieOutcome.SENT_AT_LIMIT,
                talkerName = talker?.let { (target as? WalkieTarget.Direct)?.displayName ?: it.nickname },
                onPress = {
                    if (micPermission.status !is PermissionStatus.Granted) {
                        micPermission.launchPermissionRequest()
                        false
                    } else {
                        outcome = null
                        transmitter.press()
                    }
                },
                onCancelArmedChange = { armed ->
                    cancelArmed = armed
                    view.walkieHaptic(WalkieHaptic.TICK)
                },
                onRelease = { cancel -> transmitter.release(cancel) }
            )

            // The stage already leaves room for the ripples, so the status sits close under it.
            Spacer(Modifier.height(4.dp))

            WalkieStatus(
                mode = mode,
                isLive = isLive,
                readiness = readiness,
                talkerName = talkerLabel,
                talkerColor = talkerColor,
                outcome = outcome,
                elapsedMs = elapsedSeconds * 1_000L,
                accent = accent
            )

            Spacer(Modifier.weight(1f))

            // Only while holding: the one gesture that is not obvious from the pad itself. Always
            // laid out and only faded, so showing it never moves the pad under the finger.
            val hintVisible = mode == PadMode.ON_AIR
            val hintAlpha by animateFloatAsState(
                targetValue = if (hintVisible) 1f else 0f,
                animationSpec = tween(if (hintVisible) BitchatMotion.EMPHASIZED_MS else BitchatMotion.STANDARD_MS),
                label = "walkieHintAlpha"
            )
            Text(
                text = stringResource(R.string.walkie_hint_slide_cancel),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .graphicsLayer {
                        alpha = hintAlpha
                        translationY = (1f - hintAlpha) * 6.dp.toPx()
                    }
                    .clearAndSetSemantics { }
            )
            Spacer(Modifier.height(28.dp))
        }
    }
}

/**
 * Where the voice goes, and whether it goes out live: the recipient (avatar for a person, the
 * mesh glyph for the public channel), a short scope line, and a live lamp.
 */
@Composable
private fun ChannelChip(target: WalkieTarget, readiness: WalkieReadiness, nearbyCount: Int) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val live = readiness == WalkieReadiness.LIVE
    val dotColor by animateColorAsState(
        targetValue = if (live) colorScheme.primary else palette.textTertiary,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "walkieLinkDot"
    )
    val pulse = rememberInfiniteTransition(label = "walkieLinkPulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = if (live) 0.35f else 1f,
        animationSpec = infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "walkieLinkDotAlpha"
    )

    val name = when (target) {
        WalkieTarget.PublicMesh -> "#mesh"
        is WalkieTarget.Direct -> "@${target.displayName}"
    }
    val detail = when (target) {
        WalkieTarget.PublicMesh -> stringResource(R.string.walkie_nearby_count, nearbyCount)
        is WalkieTarget.Direct -> stringResource(R.string.walkie_encrypted)
    }

    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(palette.card)
            .heightIn(min = 44.dp)
            .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (target) {
            WalkieTarget.PublicMesh -> IconTile(
                icon = Icons.Filled.Hub,
                color = colorScheme.primary,
                iconTint = colorScheme.onPrimary,
                size = 30.dp,
                modifier = Modifier.clip(CircleShape)
            )
            is WalkieTarget.Direct -> BitchatAvatar(
                name = target.displayName,
                color = colorForPeer(PeerIdentity.mesh(target.meshPeerID), palette),
                size = 30.dp
            )
        }
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            color = colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (target is WalkieTarget.Direct) {
            Icon(
                imageVector = Icons.Filled.Lock,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(13.dp)
            )
        }
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor.copy(alpha = dotColor.alpha * dotAlpha))
        )
    }
}

/** What the centre of the pad shows. */
private enum class PadFace { MIC, SENT, CANCEL, SPEAKER }

/**
 * The talk pad: a big solid disc on a stage of rings. Green and breathing at rest; held, it
 * swells, glows and turns red like an on-air lamp, with its clock running round the rim.
 * While someone else talks it shows their avatar and the waves arrive from outside.
 *
 * Everything that moves every frame (levels, waves, progress) is read inside draw lambdas, so a
 * live meter redraws the canvas without recomposing the screen.
 */
@Composable
private fun WalkiePad(
    mode: PadMode,
    accent: Color,
    micLevel: StateFlow<Float>,
    playbackLevel: StateFlow<Float>,
    progress: () -> Float,
    sentPulse: () -> Float,
    shakeOffset: () -> Float,
    showSentGlyph: Boolean,
    talkerName: String?,
    onPress: () -> Boolean,
    onCancelArmedChange: (Boolean) -> Unit,
    onRelease: (cancel: Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val transmitting = mode == PadMode.ON_AIR || mode == PadMode.CANCEL_ARMED || mode == PadMode.SENDING
    // The finger is down: feedback starts on touch, before the recorder confirms.
    var held by remember { mutableStateOf(false) }

    val animatedAccent by animateColorAsState(
        targetValue = accent,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "walkieAccent"
    )
    // Solid while it is yours to press or you are talking; a soft wash behind a speaker's avatar;
    // neutral once a release would throw the take away.
    val padFill by animateColorAsState(
        targetValue = when (mode) {
            PadMode.CANCEL_ARMED -> colorScheme.surfaceContainerHighest
            PadMode.RECEIVING -> accent.copy(alpha = 0.18f)
            else -> accent
        },
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "walkiePadFill"
    )
    val glyphTint by animateColorAsState(
        targetValue = when (mode) {
            PadMode.CANCEL_ARMED -> colorScheme.error
            PadMode.RECEIVING -> accent
            PadMode.ON_AIR -> colorScheme.onError
            PadMode.IDLE, PadMode.SENDING -> colorScheme.onPrimary
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "walkieGlyphTint"
    )
    val padScale by animateFloatAsState(
        targetValue = when {
            mode == PadMode.CANCEL_ARMED -> 0.9f
            mode == PadMode.ON_AIR -> 1.08f
            held && mode == PadMode.IDLE -> 1.05f
            mode == PadMode.SENDING -> 1.0f
            mode == PadMode.RECEIVING -> 1.02f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "walkiePadScale"
    )
    val glow by animateFloatAsState(
        targetValue = when {
            mode == PadMode.ON_AIR -> 1f
            held && mode == PadMode.IDLE -> 0.7f
            mode == PadMode.IDLE -> 0.35f
            mode == PadMode.SENDING || mode == PadMode.RECEIVING -> 0.4f
            else -> 0f
        },
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS),
        label = "walkieGlow"
    )
    val ringAlpha by animateFloatAsState(
        targetValue = if (mode == PadMode.ON_AIR || mode == PadMode.CANCEL_ARMED) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS),
        label = "walkieRingAlpha"
    )
    val outwardWaves by animateFloatAsState(
        targetValue = if (mode == PadMode.ON_AIR) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS),
        label = "walkieOutwardWaves"
    )
    val inwardWaves by animateFloatAsState(
        targetValue = if (mode == PadMode.RECEIVING) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS),
        label = "walkieInwardWaves"
    )
    val breathing by animateFloatAsState(
        targetValue = if (mode == PadMode.IDLE && !held) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS),
        label = "walkieBreathing"
    )

    // The meter follows whichever voice is in the room: ours while talking, theirs while listening.
    val level = remember { Animatable(0f) }
    val levelSource = when (mode) {
        PadMode.ON_AIR, PadMode.CANCEL_ARMED -> micLevel
        PadMode.RECEIVING -> playbackLevel
        else -> null
    }
    LaunchedEffect(levelSource) {
        if (levelSource == null) {
            level.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS))
        } else {
            levelSource.collectLatest { target ->
                level.animateTo(target, spring(dampingRatio = 0.8f, stiffness = 380f))
            }
        }
    }

    val infinite = rememberInfiniteTransition(label = "walkieStage")
    val wavePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(WAVE_MS, easing = LinearEasing)),
        label = "walkieWavePhase"
    )
    val breathPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(BREATH_MS, easing = FastOutSlowInEasing)),
        label = "walkieBreathPhase"
    )

    val latestOnPress = rememberUpdatedState(onPress)
    val latestOnCancelArmed = rememberUpdatedState(onCancelArmedChange)
    val latestOnRelease = rememberUpdatedState(onRelease)
    val holdLabel = stringResource(R.string.walkie_hold_to_talk)
    val onAirLabel = stringResource(R.string.walkie_on_air)
    val a11yTalk = stringResource(R.string.walkie_a11y_talk)
    val a11ySend = stringResource(R.string.walkie_a11y_send)
    val trackColor = colorScheme.onSurface.copy(alpha = 0.08f)

    Box(
        modifier = Modifier
            .size(PadStage)
            .offset { IntOffset(shakeOffset().dp.roundToPx(), 0) },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = PadDiameter.toPx() / 2f
            val padRadius = baseRadius * padScale
            val currentLevel = level.value

            // A soft coloured glow under the pad: faint at rest, full while held, and it
            // swells with the voice.
            val glowStrength = glow + 0.6f * currentLevel
            if (glowStrength > 0.001f) {
                val glowRadius = padRadius * (1.32f + 0.22f * currentLevel)
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to animatedAccent.copy(alpha = 0.34f * glowStrength.coerceAtMost(1.2f)),
                        0.72f to animatedAccent.copy(alpha = 0.10f * glowStrength.coerceAtMost(1.2f)),
                        1.0f to Color.Transparent,
                        center = center,
                        radius = glowRadius
                    ),
                    radius = glowRadius,
                    center = center
                )
            }

            // Idle: one slow ring that breathes out, inviting a press.
            if (breathing > 0f) {
                val p = breathPhase
                drawCircle(
                    color = animatedAccent.copy(alpha = 0.30f * (1f - p) * breathing),
                    radius = padRadius * (1f + 0.22f * p),
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx())
                )
            }

            // Talking: waves leave the pad, stronger as the voice gets louder.
            if (outwardWaves > 0f) {
                for (i in 0 until 3) {
                    val p = (wavePhase + i / 3f) % 1f
                    drawCircle(
                        color = animatedAccent.copy(
                            alpha = (1f - p) * 0.36f * (0.35f + 0.65f * currentLevel) * outwardWaves
                        ),
                        radius = padRadius * (1.08f + 0.56f * p),
                        center = center,
                        style = Stroke(width = (1.5f + 2f * currentLevel).dp.toPx())
                    )
                }
            }

            // Listening: waves arrive at the pad from outside.
            if (inwardWaves > 0f) {
                for (i in 0 until 3) {
                    val p = (wavePhase + i / 3f) % 1f
                    drawCircle(
                        color = animatedAccent.copy(
                            alpha = p * 0.34f * (0.35f + 0.65f * currentLevel) * inwardWaves
                        ),
                        radius = padRadius * (1.62f - 0.62f * p),
                        center = center,
                        style = Stroke(width = (1.25f + 2f * currentLevel).dp.toPx())
                    )
                }
            }

            // Sent: a single ring that flies off the pad.
            val sent = sentPulse()
            if (sent < 1f) {
                drawCircle(
                    color = animatedAccent.copy(alpha = 0.6f * (1f - sent)),
                    radius = padRadius * (1f + 0.75f * sent),
                    center = center,
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }

            // The pad itself: a solid disc.
            drawCircle(color = padFill, radius = padRadius, center = center)

            // While on air a ring just outside the pad becomes the clock: a faint track that
            // fills toward the cap.
            if (ringAlpha > 0f) {
                val ringRadius = padRadius + ProgressRingGap.toPx()
                val stroke = ProgressRingWidth.toPx()
                drawCircle(
                    color = trackColor.copy(alpha = trackColor.alpha * ringAlpha),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = stroke)
                )
                drawArc(
                    color = animatedAccent.copy(alpha = ringAlpha),
                    startAngle = -90f,
                    sweepAngle = 360f * progress(),
                    useCenter = false,
                    topLeft = Offset(center.x - ringRadius, center.y - ringRadius),
                    size = Size(ringRadius * 2f, ringRadius * 2f),
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
        }

        // Touch target: the disc only, so a press near the edge of the stage does nothing.
        Box(
            modifier = Modifier
                .size(PadDiameter)
                .clip(CircleShape)
                .semantics {
                    role = Role.Button
                    contentDescription = holdLabel
                    if (transmitting) stateDescription = onAirLabel
                    // Screen readers cannot hold; a double-tap starts, the next one sends.
                    onClick(label = if (transmitting) a11ySend else a11yTalk) {
                        if (transmitting) latestOnRelease.value(false) else latestOnPress.value()
                        true
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        held = true
                        try {
                            val started = latestOnPress.value()
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val radius = size.width / 2f
                            var armed = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                // Swallow the whole gesture so the sheet never drags underneath a hold.
                                change.consume()
                                if (!change.pressed) break
                                if (!started) continue
                                val nowArmed = WalkieTalkieRules.isCancelGesture(
                                    (change.position - center).getDistance(),
                                    radius
                                )
                                if (nowArmed != armed) {
                                    armed = nowArmed
                                    latestOnCancelArmed.value(armed)
                                }
                            }
                            if (started) latestOnRelease.value(armed)
                        } finally {
                            held = false
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val face = when {
                showSentGlyph && mode == PadMode.IDLE -> PadFace.SENT
                mode == PadMode.CANCEL_ARMED -> PadFace.CANCEL
                mode == PadMode.RECEIVING -> PadFace.SPEAKER
                else -> PadFace.MIC
            }
            AnimatedContent(
                targetState = face,
                transitionSpec = {
                    (scaleIn(spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium), initialScale = 0.6f) +
                        fadeIn(tween(BitchatMotion.STANDARD_MS))) togetherWith
                        (scaleOut(tween(BitchatMotion.QUICK_MS), targetScale = 0.6f) +
                            fadeOut(tween(BitchatMotion.QUICK_MS)))
                },
                label = "walkieGlyph"
            ) { shown ->
                val glyphModifier = Modifier.scale(padScale)
                if (shown == PadFace.SPEAKER && talkerName != null) {
                    // Who is talking, right where you look: their avatar fills the pad.
                    BitchatAvatar(
                        name = talkerName,
                        color = accent,
                        size = SpeakerAvatarSize,
                        modifier = glyphModifier
                    )
                } else {
                    Icon(
                        imageVector = when (shown) {
                            PadFace.SENT -> Icons.Filled.Check
                            PadFace.CANCEL -> Icons.Filled.Close
                            PadFace.SPEAKER -> Icons.AutoMirrored.Filled.VolumeUp
                            PadFace.MIC -> Icons.Filled.Mic
                        },
                        contentDescription = null,
                        tint = glyphTint,
                        modifier = glyphModifier.size(PadGlyphSize)
                    )
                }
            }
        }
    }
}

@Composable
private fun WalkieStatus(
    mode: PadMode,
    isLive: Boolean,
    readiness: WalkieReadiness,
    talkerName: String?,
    talkerColor: Color?,
    outcome: WalkieOutcome?,
    elapsedMs: Long,
    accent: Color
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current

    // The headline changes rarely and animates; the clock ticks underneath it without animating.
    val headline: Pair<String, Color> = when {
        mode == PadMode.CANCEL_ARMED -> stringResource(R.string.walkie_release_to_cancel) to colorScheme.error
        mode == PadMode.SENDING -> stringResource(R.string.walkie_sending) to colorScheme.primary
        mode == PadMode.ON_AIR -> stringResource(
            if (isLive) R.string.walkie_on_air else R.string.walkie_recording
        ) to accent
        outcome != null -> when (outcome) {
            WalkieOutcome.SENT -> stringResource(R.string.walkie_sent) to colorScheme.primary
            WalkieOutcome.SENT_AT_LIMIT -> stringResource(R.string.walkie_sent_at_limit) to colorScheme.primary
            WalkieOutcome.CANCELED -> stringResource(R.string.walkie_canceled) to colorScheme.onSurfaceVariant
            WalkieOutcome.TOO_SHORT -> stringResource(R.string.walkie_too_short) to palette.accentOrange
            WalkieOutcome.FAILED -> stringResource(R.string.walkie_failed) to colorScheme.error
        }
        mode == PadMode.RECEIVING && talkerName != null ->
            stringResource(R.string.walkie_talking, talkerName) to (talkerColor ?: colorScheme.primary)
        else -> stringResource(R.string.walkie_hold_to_talk) to colorScheme.onSurface
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OnAirDot(visible = mode == PadMode.ON_AIR && isLive, color = accent)
            AnimatedContent(
                targetState = headline,
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    (fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                        slideInVertically(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) { it / 3 }) togetherWith
                        (fadeOut(tween(BitchatMotion.QUICK_MS)) +
                            slideOutVertically(tween(BitchatMotion.QUICK_MS)) { -it / 3 }) using
                        SizeTransform(clip = false)
                },
                label = "walkieHeadline"
            ) { (text, color) ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleLarge,
                    color = color,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        val transmitting = mode == PadMode.ON_AIR || mode == PadMode.CANCEL_ARMED || mode == PadMode.SENDING
        val detail = when {
            transmitting -> "${WalkieTalkieRules.clockLabel(elapsedMs)} / " +
                WalkieTalkieRules.clockLabel(WalkieTalkieRules.MAX_TRANSMISSION_MS)
            mode == PadMode.RECEIVING -> stringResource(R.string.walkie_playing_live)
            else -> when (readiness) {
                WalkieReadiness.LIVE -> stringResource(R.string.walkie_ready_live)
                WalkieReadiness.VOICE_NOTE -> stringResource(R.string.walkie_ready_voice_note)
                WalkieReadiness.LIVE_OFF -> stringResource(R.string.walkie_ready_live_off)
            }
        }
        Text(
            text = detail,
            // The running clock is data: mono keeps its digits from jittering as they tick.
            style = if (transmitting) {
                MaterialTheme.typography.bodyMedium.copy(fontFamily = BitchatMonoFontFamily)
            } else {
                MaterialTheme.typography.bodyMedium
            },
            color = if (transmitting) colorScheme.onSurface.copy(alpha = 0.8f) else colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.heightIn(min = 20.dp)
        )
    }
}

/** A small blinking light next to "on air", like the lamp on a studio door. */
@Composable
private fun OnAirDot(visible: Boolean, color: Color, size: Dp = 9.dp) {
    val width by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "onAirDotWidth"
    )
    if (width <= 0f) return
    val blink = rememberInfiniteTransition(label = "onAirBlink")
    val phase by blink.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_200, easing = LinearEasing)),
        label = "onAirBlinkPhase"
    )
    val alpha = 0.55f + 0.45f * ((sin(phase * 2f * PI.toFloat()) + 1f) / 2f)
    Box(
        Modifier
            .padding(end = 10.dp * width)
            .size(size * width)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha * width))
    )
}

private enum class WalkieHaptic { KEY_DOWN, TICK, SENT, REJECT }

private fun View.walkieHaptic(kind: WalkieHaptic) {
    val constant = when (kind) {
        WalkieHaptic.KEY_DOWN -> HapticFeedbackConstants.LONG_PRESS
        WalkieHaptic.TICK -> HapticFeedbackConstants.CLOCK_TICK
        WalkieHaptic.SENT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        WalkieHaptic.REJECT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
    }
    runCatching { performHapticFeedback(constant) }
}
