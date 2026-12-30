package com.bitchat.watch.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.avatarWash
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.ui.walkie.WalkieOutcome
import com.bitchat.android.ui.walkie.WalkieReadiness
import com.bitchat.android.ui.walkie.WalkieTalkieRules
import com.bitchat.android.ui.walkie.WalkieTarget
import com.bitchat.android.ui.walkie.WalkieTransmitState
import com.bitchat.android.ui.walkie.WalkieTransmitter
import com.bitchat.android.ui.walkie.asWalkieRecorder
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.ui.theme.ChatVisualTokens
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Share of the display's short side the talk pad takes. */
private const val PAD_FRACTION = 0.44f

/** Vertical centre of the pad, as a share of the display height; the status lines sit below it. */
private const val PAD_CENTER_Y = 0.49f

private const val OUTCOME_VISIBLE_MS = 1_400L

/** How far the halo stands out from the pad, as a share of its radius: in silence, and what a full
 * voice adds. Together they end where the status line begins. */
private const val HALO_REST = 0.08f
private const val HALO_REACH = 0.12f

internal enum class WalkieMode { IDLE, RECEIVING, ON_AIR, CANCEL_ARMED, SENDING }

/**
 * The watch's walkie-talkie: the whole round display is the radio.
 *
 * Hold the pad to talk; audio streams live when a route exists and the finished note lands in
 * the conversation on release, exactly as from the chat's microphone. Slide off the pad before
 * lifting to cancel. Incoming live voice for this conversation plays aloud on its own and the
 * pad follows the voice. The hold lifecycle and its rules are the phone's
 * ([WalkieTransmitter], [WalkieTalkieRules]), shared rather than re-implemented.
 *
 * [active] is false while the page is off screen or only revealed behind a swipe: the screen
 * then never holds the microphone or keeps the display awake.
 *
 * The pad consumes every pointer event of a hold, so neither the home pager nor swipe-back can
 * start a drag under the finger.
 */
@Composable
fun WalkieTalkieScreen(
    target: WalkieTarget,
    active: Boolean,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val palette = LocalPaperPalette.current
    val colors = MaterialTheme.colorScheme
    val mesh = WearMeshService.peek()

    val liveVoice = remember(context) { LiveVoiceManager.getInstance(context) }
    val talkers by liveVoice.activeTalkers.collectAsState()
    val peers by AppStateStore.peers.collectAsState()
    // Re-read on (re)activation: the switch lives on the menu page beside this one.
    val liveEnabled = remember(active) { LiveVoicePreferences.isEnabled(context) }
    var sessionEstablished by remember(target.peerIDOrNull) {
        mutableStateOf((target as? WalkieTarget.Direct)?.let { mesh?.hasEstablishedSession(it.peerID) } == true)
    }
    if (target is WalkieTarget.Direct) {
        LaunchedEffect(target.peerID, active) {
            if (!active) return@LaunchedEffect
            var handshakeRequested = false
            while (isActive) {
                val currentMesh = WearMeshService.peek()
                val established = currentMesh?.hasEstablishedSession(target.peerID) == true
                sessionEstablished = established
                if (!established && !handshakeRequested && currentMesh != null) {
                    handshakeRequested = true
                    runCatching { currentMesh.initiateNoiseHandshake(target.peerID) }
                }
                delay(2_000)
            }
        }
    }
    val runtime = remember(context) { WearGroupRuntime.getInstance(context) }
    var groupListeners by remember(target.peerIDOrNull) {
        mutableIntStateOf((target as? WalkieTarget.Group)?.let { runtime.liveListenerCount(it.conversationID) } ?: 0)
    }
    if (target is WalkieTarget.Group) {
        LaunchedEffect(target.conversationID, active) {
            if (!active) return@LaunchedEffect
            runtime.prepareLiveVoice(target.conversationID)
            while (isActive) {
                groupListeners = runtime.liveListenerCount(target.conversationID)
                delay(1_000)
            }
        }
    }
    val canStreamLive = when (target) {
        WalkieTarget.PublicMesh -> mesh != null && peers.isNotEmpty()
        is WalkieTarget.Direct -> mesh != null && sessionEstablished
        is WalkieTarget.Group -> groupListeners > 0
    }
    val readiness = WalkieTalkieRules.readiness(liveEnabled, canStreamLive)
    val talker = WalkieTalkieRules.talkerFor(target, talkers)
    val talkerColor = talker?.let { colorForPeer(PeerIdentity.mesh(it.peerID), palette) }
    val talkerLabel = talker?.let { (target as? WalkieTarget.Direct)?.displayName ?: it.nickname }

    val scope = rememberCoroutineScope()
    val latestPeersNotEmpty = rememberUpdatedState(peers.isNotEmpty())
    val peerIDOrNull = target.peerIDOrNull
    val transmitter = remember(peerIDOrNull) {
        WalkieTransmitter(
            scope = scope,
            recorderFactory = {
                if (target is WalkieTarget.Group) {
                    // Checked on press: without a listener the hold does not start.
                    return@WalkieTransmitter VoiceRecorder(
                        context,
                        checkNotNull(runtime.liveVoiceTarget(target.conversationID)) { "No one in range" }
                    ).asWalkieRecorder()
                }
                val currentMesh = WearMeshService.peek()
                val canLiveNow = canStreamWalkieLive(
                    peerIDOrNull = peerIDOrNull,
                    mesh = currentMesh,
                    hasPeers = latestPeersNotEmpty.value,
                )
                val liveTarget = if (
                    currentMesh != null && LiveVoicePreferences.isEnabled(context) && canLiveNow
                ) {
                    LiveVoiceTarget { payload -> currentMesh.sendVoiceFrame(peerIDOrNull, payload) }
                } else {
                    null
                }
                VoiceRecorder(context, liveTarget).asWalkieRecorder()
            },
            onSend = { path ->
                WearMeshService.peek()?.let { currentMesh ->
                    currentMesh.serviceScope.launch(Dispatchers.IO) {
                        if (target is WalkieTarget.Group) {
                            sendGroupVoice(currentMesh, runtime, target.conversationID, path, isHeard = true)
                        } else {
                            sendVoiceNote(currentMesh, peerIDOrNull, path)
                        }
                    }
                }
            },
        )
    }
    val transmitState by transmitter.state.collectAsState()
    var cancelArmed by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<WalkieOutcome?>(null) }

    // The microphone never outlives the page, the screen, or the app being in front.
    DisposableEffect(transmitter) { onDispose { transmitter.cancel() } }
    LaunchedEffect(active) { if (!active) transmitter.release(cancel = true) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, transmitter) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                transmitter.cancel()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (active) {
        // A radio you are holding should not go dark mid-sentence.
        DisposableEffect(view) {
            val previous = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = previous }
        }
        // A DM's radio claims its conversation so its incoming voice auto-plays here and
        // incoming notes from this peer do not raise unread counts or notifications over the
        // radio. The mesh radio shares the home screen's claim instead (see WearScreenContent).
        if (target is WalkieTarget.Group) {
            DisposableEffect(target.conversationID) {
                liveVoice.showGroup(target.conversationID)
                WearChatState.openDm(target.conversationID)
                WearNotificationCoordinator.getInstance(context).clearConversation(target.conversationID)
                onDispose { releaseDirectWalkieConversation(liveVoice) }
            }
        }
        if (target is WalkieTarget.Direct) {
            DisposableEffect(target.peerID) {
                claimDirectWalkieConversation(
                    peerID = target.peerID,
                    liveVoice = liveVoice,
                    clearNotifications = {
                        WearNotificationCoordinator.getInstance(context).clearConversation(it)
                    },
                )
                onDispose { releaseDirectWalkieConversation(liveVoice) }
            }
        }
    }

    // No "gesture owned" signal to the pager or swipe-back: the pad consumes its whole hold, so
    // neither can start a drag under it, and flipping their swipe switch mid-hold would reset
    // the pointer stream and end the hold early.
    val isTransmitting = transmitState != WalkieTransmitState.Idle

    val sentPulse = remember { Animatable(1f) }
    val shake = remember { Animatable(0f) }
    LaunchedEffect(transmitter) {
        transmitter.outcomes.collectLatest { result ->
            outcome = result
            when (result) {
                WalkieOutcome.SENT, WalkieOutcome.SENT_AT_LIMIT -> {
                    WearHaptics.click(context)
                    launch {
                        sentPulse.snapTo(0f)
                        sentPulse.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
                    }
                }
                WalkieOutcome.CANCELED -> WearHaptics.reject(context)
                WalkieOutcome.TOO_SHORT, WalkieOutcome.FAILED -> {
                    WearHaptics.reject(context)
                    launch {
                        shake.snapTo(0f)
                        shake.animateTo(
                            0f,
                            keyframes {
                                durationMillis = 360
                                -8f at 50
                                7f at 110
                                -5f at 180
                                3f at 250
                                -1f at 310
                            }
                        )
                    }
                }
            }
            delay(OUTCOME_VISIBLE_MS)
            outcome = null
        }
    }

    var elapsedMs by remember { mutableLongStateOf(0L) }
    val onAir = transmitState as? WalkieTransmitState.OnAir
    LaunchedEffect(onAir?.startedAtMs) {
        if (onAir == null) return@LaunchedEffect
        WearHaptics.knock(context)
        while (isActive) {
            withFrameMillis { elapsedMs = System.currentTimeMillis() - onAir.startedAtMs }
        }
    }
    LaunchedEffect(transmitState) {
        if (transmitState == WalkieTransmitState.Idle) cancelArmed = false
    }

    val isLive = when (val state = transmitState) {
        is WalkieTransmitState.OnAir -> state.isLive
        is WalkieTransmitState.Sending -> state.isLive
        else -> false
    }
    val mode = when {
        transmitState is WalkieTransmitState.Sending -> WalkieMode.SENDING
        isTransmitting && cancelArmed -> WalkieMode.CANCEL_ARMED
        isTransmitting -> WalkieMode.ON_AIR
        talker != null -> WalkieMode.RECEIVING
        else -> WalkieMode.IDLE
    }
    val elapsedSeconds by remember { derivedStateOf { elapsedMs / 1_000L } }
    val pastWarning by remember { derivedStateOf { WalkieTalkieRules.isNearLimit(elapsedMs) } }
    val nearLimit = mode == WalkieMode.ON_AIR && pastWarning
    val accent = when (mode) {
        // Talking is red already, so leaving it takes the red away.
        WalkieMode.CANCEL_ARMED -> palette.inkFaint
        WalkieMode.RECEIVING -> talkerColor ?: palette.ink
        WalkieMode.ON_AIR -> if (nearLimit) palette.accentOrange else palette.accentRed
        else -> palette.ink
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* The next hold starts talking; a hold cannot survive a permission dialog. */ }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(colors.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        val shortSide = min(maxWidth.value, maxHeight.value)
        val padDiameter = (shortSide * PAD_FRACTION).dp
        val padCenterY = maxHeight * PAD_CENTER_Y

        WalkieStage(
            mode = mode,
            accent = accent,
            micLevel = transmitter.micLevel,
            playbackLevel = liveVoice.playbackLevel,
            padDiameter = padDiameter,
            padCenterYFraction = PAD_CENTER_Y,
            progress = { WalkieTalkieRules.progress(elapsedMs) },
            sentPulse = { sentPulse.value },
        )

        // Top: where the voice goes, or the one gesture that is not obvious while holding.
        ChannelLine(
            target = target,
            count = when (target) {
                WalkieTarget.PublicMesh -> peers.size
                is WalkieTarget.Group -> groupListeners
                is WalkieTarget.Direct -> null
            },
            live = readiness == WalkieReadiness.LIVE,
            active = active,
            showCancelHint = mode == WalkieMode.ON_AIR,
            modifier = Modifier.padding(top = (shortSide * 0.15f).dp),
        )

        WalkiePad(
            active = active,
            mode = mode,
            accent = accent,
            diameter = padDiameter,
            showSentGlyph = outcome == WalkieOutcome.SENT || outcome == WalkieOutcome.SENT_AT_LIMIT,
            shakeOffset = { shake.value },
            onPress = {
                if (!active) {
                    false
                } else {
                    val granted = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        false
                    } else if (target is WalkieTarget.Group && !canTalkToGroup(context, runtime, target)) {
                        // Without internet there is no voice note to fall back on.
                        WearHaptics.reject(context)
                        runtime.prepareLiveVoice(target.conversationID)
                        false
                    } else {
                        cancelArmed = false
                        outcome = null
                        // Not when it ended: the time ring and the clock are still fading out then.
                        transmitter.press().also { hasStarted -> if (hasStarted) elapsedMs = 0L }
                    }
                }
            },
            onCancelArmedChange = { armed ->
                if (canArmWalkieCancel(transmitter.state.value)) {
                    cancelArmed = armed
                    WearHaptics.tick(context)
                }
            },
            onRelease = { cancel ->
                cancelArmed = false
                transmitter.release(cancel)
            },
            modifier = Modifier.offset(y = padCenterY - padDiameter / 2),
        )

        WalkieStatus(
            mode = mode,
            isLive = isLive,
            readiness = readiness,
            isGroup = target is WalkieTarget.Group,
            talkerLabel = talkerLabel,
            talkerColor = talkerColor,
            outcome = outcome,
            elapsedMs = elapsedSeconds * 1_000L,
            accent = accent,
            modifier = Modifier
                .offset(y = padCenterY + padDiameter / 2 + (shortSide * 0.04f).dp)
                .fillMaxWidth(0.78f),
        )
    }
}

/** "Mesh 3" or "alice", with a light that breathes while a live route is up. */
@Composable
private fun ChannelLine(
    target: WalkieTarget,
    /** How many would hear us, where that is not just one person. */
    count: Int?,
    live: Boolean,
    active: Boolean,
    showCancelHint: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    AnimatedContent(
        targetState = showCancelHint,
        transitionSpec = {
            fadeIn(tween(BitchatMotion.STANDARD_MS)) togetherWith fadeOut(tween(BitchatMotion.QUICK_MS))
        },
        contentAlignment = Alignment.Center,
        label = "walkieChannelLine",
        modifier = modifier,
    ) { hint ->
        if (hint) {
            Text(
                text = "Slide off to cancel",
                style = ChatVisualTokens.HintStyle,
                color = palette.inkFaint,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics { },
            )
        } else {
            val dotColor by animateColorAsState(
                targetValue = if (live) palette.accentGreen else palette.inkFaint,
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                label = "walkieLinkDot",
            )
            val dotAlphaState = if (live && active) {
                rememberInfiniteTransition(label = "walkieLinkPulse").animateFloat(
                    initialValue = 1f,
                    targetValue = 0.35f,
                    animationSpec = infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                    label = "walkieLinkDotAlpha",
                )
            } else {
                null
            }
            val (name, nameColor) = when (target) {
                WalkieTarget.PublicMesh -> "Mesh" to palette.ink
                is WalkieTarget.Direct ->
                    target.displayName to colorForPeer(PeerIdentity.mesh(target.peerID), palette)
                is WalkieTarget.Group -> target.name to palette.ink
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(5.dp)
                        .graphicsLayer { alpha = dotAlphaState?.value ?: 1f }
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Text(
                    text = name,
                    style = ChatVisualTokens.SenderStyle,
                    color = nameColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 5.dp).weight(1f, fill = false),
                )
                if (count != null) {
                    Text(
                        text = "$count",
                        style = ChatVisualTokens.MonoValueStyle,
                        color = palette.inkFaint,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 6.dp).easedCountWidth(),
                    )
                }
            }
        }
    }
}

/**
 * Everything around the pad, drawn on one canvas across the whole display: a halo that is the
 * level of the voice, the ring that leaves with a sent message, and the time budget around the
 * bezel. At rest it draws nothing. Per-frame values are read in the draw phase only.
 */
@Composable
private fun WalkieStage(
    mode: WalkieMode,
    accent: Color,
    micLevel: kotlinx.coroutines.flow.StateFlow<Float>,
    playbackLevel: kotlinx.coroutines.flow.StateFlow<Float>,
    padDiameter: androidx.compose.ui.unit.Dp,
    padCenterYFraction: Float,
    progress: () -> Float,
    sentPulse: () -> Float,
) {
    val palette = LocalPaperPalette.current
    val animatedAccent by animateColorAsState(accent, tween(BitchatMotion.STANDARD_MS), label = "walkieStageAccent")
    val transmitting = mode == WalkieMode.ON_AIR || mode == WalkieMode.CANCEL_ARMED || mode == WalkieMode.SENDING
    val mic by micLevel.collectAsState()
    val playback by playbackLevel.collectAsState()
    val rawLevel = when (mode) {
        WalkieMode.ON_AIR, WalkieMode.CANCEL_ARMED -> mic
        WalkieMode.RECEIVING -> playback
        else -> 0f
    }
    val level = remember { Animatable(0f) }
    LaunchedEffect(rawLevel) { level.animateTo(rawLevel, tween(90, easing = LinearEasing)) }

    val hasVoice = mode == WalkieMode.ON_AIR || mode == WalkieMode.RECEIVING
    val halo by animateFloatAsState(if (hasVoice) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieHalo")
    val bezel by animateFloatAsState(if (transmitting) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieBezel")
    val trackColor = palette.hairline

    Canvas(Modifier.fillMaxSize()) {
        val center = Offset(size.width / 2f, size.height * padCenterYFraction)
        val padRadius = padDiameter.toPx() / 2f
        // The sent ring runs to the display edge, measured from the pad's (slightly raised) centre.
        val reach = min(size.width, size.height) / 2f + (size.height / 2f - center.y)
        val currentLevel = level.value

        if (halo > 0f) {
            drawCircle(
                color = animatedAccent.copy(alpha = 0.24f),
                radius = padRadius * (1f + (HALO_REST + HALO_REACH * currentLevel) * halo),
                center = center,
            )
        }
        val sent = sentPulse()
        if (sent < 1f) {
            drawCircle(
                color = animatedAccent.copy(alpha = 0.55f * (1f - sent)),
                radius = padRadius + (reach - padRadius) * sent,
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
        }

        // The minute budget runs around the bezel: the Wear idiom for a countdown.
        if (bezel > 0f) {
            val stroke = 4.dp.toPx()
            val inset = 3.dp.toPx() + stroke / 2f
            val diameter = min(size.width, size.height) - inset * 2f
            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
            val arcSize = Size(diameter, diameter)
            drawArc(
                color = trackColor.copy(alpha = bezel),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke),
            )
            val sweep = 360f * progress()
            if (sweep > 0f) {
                drawArc(
                    color = animatedAccent.copy(alpha = bezel),
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
    }
}

/** The talk pad: a flat disc that fills with red on air, and whose touch target is the disc itself. */
@Composable
internal fun WalkiePad(
    active: Boolean,
    mode: WalkieMode,
    accent: Color,
    diameter: androidx.compose.ui.unit.Dp,
    showSentGlyph: Boolean,
    shakeOffset: () -> Float,
    onPress: () -> Boolean,
    onCancelArmedChange: (Boolean) -> Unit,
    onRelease: (cancel: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val transmitting = mode == WalkieMode.ON_AIR || mode == WalkieMode.CANCEL_ARMED || mode == WalkieMode.SENDING
    val padScale by animateFloatAsState(
        targetValue = when (mode) {
            WalkieMode.ON_AIR -> 1.06f
            WalkieMode.CANCEL_ARMED -> 0.92f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "walkiePadScale",
    )
    val palette = LocalPaperPalette.current
    val fill by animateColorAsState(
        targetValue = when (mode) {
            WalkieMode.ON_AIR -> accent
            WalkieMode.RECEIVING -> avatarWash(accent, palette)
            else -> palette.card
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "walkiePadFill",
    )
    val glyphTint by animateColorAsState(
        targetValue = when (mode) {
            WalkieMode.ON_AIR -> palette.onAccentRed
            WalkieMode.RECEIVING -> accent
            WalkieMode.CANCEL_ARMED -> palette.accentRed
            else -> palette.ink
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "walkiePadGlyph",
    )
    val latestActive = rememberUpdatedState(active)
    val latestOnPress = rememberUpdatedState(onPress)
    val latestOnArmed = rememberUpdatedState(onCancelArmedChange)
    val latestOnRelease = rememberUpdatedState(onRelease)

    Box(
        modifier = modifier
            .offset { IntOffset(shakeOffset().dp.roundToPx(), 0) }
            .size(diameter)
            .scale(padScale)
            .clip(CircleShape)
            .background(fill)
            .semantics {
                role = Role.Button
                contentDescription = "Hold to talk"
                if (transmitting) stateDescription = "On air"
                if (active) {
                    // Screen readers cannot hold: a double-tap starts, the next one sends.
                    onClick(label = if (transmitting) "Send" else "Start talking") {
                        if (transmitting) latestOnRelease.value(false) else latestOnPress.value()
                        true
                    }
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestActive.value) return@awaitEachGesture
                    down.consume()
                    var started = false
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.width / 2f
                    var armed = false
                    var lifted = false
                    try {
                        started = latestOnPress.value()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                lifted = change.changedToUp()
                                change.consume()
                                break
                            }
                            // Swallow the whole hold so the pager or swipe-back never moves under it.
                            change.consume()
                            if (!started) continue
                            val nowArmed = WalkieTalkieRules.isCancelGesture((change.position - center).getDistance(), radius)
                            if (nowArmed != armed) {
                                armed = nowArmed
                                latestOnArmed.value(armed)
                            }
                        }
                    } finally {
                        if (started) latestOnRelease.value(armed || !lifted)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val glyph: ImageVector = when {
            showSentGlyph && mode == WalkieMode.IDLE -> PaperIcons.Check
            mode == WalkieMode.CANCEL_ARMED -> PaperIcons.Close
            mode == WalkieMode.RECEIVING -> PaperIcons.Volume
            else -> PaperIcons.Mic
        }
        AnimatedContent(
            targetState = glyph,
            transitionSpec = {
                (scaleIn(spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium), initialScale = 0.6f) +
                    fadeIn(tween(BitchatMotion.STANDARD_MS))) togetherWith
                    (scaleOut(tween(BitchatMotion.QUICK_MS), targetScale = 0.6f) + fadeOut(tween(BitchatMotion.QUICK_MS)))
            },
            label = "walkieGlyph",
        ) { icon ->
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = glyphTint,
                // The cross is what tells canceling from talking, so it is the largest.
                modifier = Modifier.size(diameter * if (icon == PaperIcons.Close) 0.5f else 0.36f),
            )
        }
    }
}

private data class WalkieDetail(val text: String, val isClock: Boolean)

/** Headline and detail under the pad: what the radio is doing, and the clock while on air. */
@Composable
private fun WalkieStatus(
    mode: WalkieMode,
    isLive: Boolean,
    readiness: WalkieReadiness,
    /** A group is only ever heard live. */
    isGroup: Boolean,
    talkerLabel: String?,
    talkerColor: Color?,
    outcome: WalkieOutcome?,
    elapsedMs: Long,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val headline: Pair<String, Color> = when {
        mode == WalkieMode.CANCEL_ARMED -> "Lift to cancel" to colors.onSurface
        mode == WalkieMode.SENDING -> "Sending…" to colors.onSurface
        mode == WalkieMode.ON_AIR -> (if (isLive) "On air" else "Recording") to accent
        outcome != null -> when (outcome) {
            WalkieOutcome.SENT -> "Sent" to colors.onSurface
            WalkieOutcome.SENT_AT_LIMIT -> "Sent · 1 min limit" to colors.onSurface
            WalkieOutcome.CANCELED -> "Canceled" to colors.onSurfaceVariant
            WalkieOutcome.TOO_SHORT -> "Hold longer" to palette.accentOrange
            WalkieOutcome.FAILED -> "Mic unavailable" to colors.error
        }
        mode == WalkieMode.RECEIVING && talkerLabel != null -> talkerLabel to (talkerColor ?: colors.primary)
        else -> "Hold to talk" to colors.onSurface
    }
    val transmitting = mode == WalkieMode.ON_AIR || mode == WalkieMode.CANCEL_ARMED || mode == WalkieMode.SENDING
    val detail = when {
        transmitting -> WalkieTalkieRules.clockLabel(elapsedMs) + " / " +
            WalkieTalkieRules.clockLabel(WalkieTalkieRules.MAX_TRANSMISSION_MS)
        mode == WalkieMode.RECEIVING -> "Talking · live"
        else -> when (readiness) {
            WalkieReadiness.LIVE -> "Live"
            WalkieReadiness.INTERNET -> "Online"
            WalkieReadiness.VOICE_NOTE -> if (isGroup) "No one in range" else "No live link · note"
            WalkieReadiness.LIVE_OFF -> if (isGroup) "Turn on Live talk" else "Live off · note"
        }
    }

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OnAirDot(visible = mode == WalkieMode.ON_AIR && isLive, color = accent)
            AnimatedContent(
                targetState = headline,
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    fadeIn(tween(BitchatMotion.STANDARD_MS)) togetherWith
                        fadeOut(tween(BitchatMotion.QUICK_MS)) using SizeTransform(clip = false)
                },
                label = "walkieHeadline",
            ) { (text, color) ->
                Text(
                    text = text,
                    style = ChatVisualTokens.SenderStyle.copy(fontSize = 15.sp, lineHeight = 19.sp),
                    color = color,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        WearSwap(
            state = WalkieDetail(detail, isClock = transmitting),
            modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
            // The clock ticks in place.
            contentKey = { if (it.isClock) null else it.text },
        ) { shown ->
            Text(
                text = shown.text,
                style = ChatVisualTokens.TimestampStyle,
                color = if (shown.isClock) palette.inkMuted else palette.inkFaint,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

/** The blinking lamp beside "on air". */
@Composable
private fun OnAirDot(visible: Boolean, color: Color) {
    val width by animateFloatAsState(if (visible) 1f else 0f, tween(BitchatMotion.STANDARD_MS), label = "walkieOnAirWidth")
    if (width <= 0f) return
    val blink = rememberInfiniteTransition(label = "walkieOnAirBlink")
    val phase by blink.animateFloat(0f, 1f, infiniteRepeatable(tween(1_200, easing = LinearEasing)), label = "walkieOnAirPhase")
    val alpha = 0.55f + 0.45f * ((sin(phase * 2f * PI.toFloat()) + 1f) / 2f)
    Box(
        Modifier
            .padding(end = 6.dp * width)
            .size(7.dp * width)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha * width))
    )
}

/**
 * Cancel can only be armed while the user is actively holding a transmission (opening the mic or
 * on air). Once the hold finishes at the 60 s cap, moves into its release tail, or fails back to
 * idle, dragging the finger away before lifting must not arm cancel or buzz.
 */
internal fun canArmWalkieCancel(state: WalkieTransmitState): Boolean =
    state is WalkieTransmitState.Starting || state is WalkieTransmitState.OnAir

private fun canTalkToGroup(
    context: android.content.Context,
    runtime: WearGroupRuntime,
    target: WalkieTarget.Group
): Boolean = LiveVoicePreferences.isEnabled(context) && runtime.liveListenerCount(target.conversationID) > 0

internal fun canStreamWalkieLive(
    peerIDOrNull: String?,
    mesh: WearMeshService?,
    hasPeers: Boolean,
): Boolean = if (peerIDOrNull == null) {
    mesh != null && hasPeers
} else {
    mesh?.hasEstablishedSession(peerIDOrNull) == true
}

internal fun claimDirectWalkieConversation(
    peerID: String,
    liveVoice: LiveVoiceManager,
    clearNotifications: (String) -> Unit,
) {
    liveVoice.showDirectMessage(peerID)
    WearChatState.openDm(peerID)
    clearNotifications(peerID)
}

internal fun releaseDirectWalkieConversation(liveVoice: LiveVoiceManager) {
    WearChatState.closeDm()
    liveVoice.clearVisibleConversation()
}
