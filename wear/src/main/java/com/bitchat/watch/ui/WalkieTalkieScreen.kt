package com.bitchat.watch.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.wear.compose.material3.MaterialTheme
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.ui.walkie.WalkieOutcome
import com.bitchat.android.ui.walkie.WalkieReadiness
import com.bitchat.android.ui.walkie.WalkieTalkieRules
import com.bitchat.android.ui.walkie.WalkieTarget
import com.bitchat.android.ui.walkie.WalkieTransmitState
import com.bitchat.android.ui.walkie.WalkieTransmitter
import com.bitchat.android.ui.walkie.asWalkieRecorder
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.min

/** Share of the display's short side the talk pad takes. */
private const val PAD_FRACTION = 0.44f

/** Vertical centre of the pad, as a share of the display height; the status lines sit below it. */
private const val PAD_CENTER_Y = 0.49f

private const val OUTCOME_VISIBLE_MS = 1_400L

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
    val palette = LocalBitchatPalette.current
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
    val canStreamLive = when (target) {
        WalkieTarget.PublicMesh -> mesh != null && peers.isNotEmpty()
        is WalkieTarget.Direct -> mesh != null && sessionEstablished
        // The watch is in no groups, so it never opens on one.
        is WalkieTarget.Group -> false
    }
    val readiness = WalkieTalkieRules.readiness(liveEnabled, canStreamLive)
    val talker = WalkieTalkieRules.talkerFor(target, talkers)
    val talkerColor = talker?.let { colorForPeer(PeerIdentity.mesh(it.peerID), palette) }
    val talkerLabel = talker?.let { "@" + ((target as? WalkieTarget.Direct)?.displayName ?: it.nickname) }

    val scope = rememberCoroutineScope()
    val latestPeersNotEmpty = rememberUpdatedState(peers.isNotEmpty())
    val peerIDOrNull = target.peerIDOrNull
    val transmitter = remember(peerIDOrNull) {
        WalkieTransmitter(
            scope = scope,
            recorderFactory = {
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
                        sendVoiceNote(currentMesh, peerIDOrNull, path)
                    }
                }
            },
        )
    }
    val transmitState by transmitter.state.collectAsState()
    var cancelArmed by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<WalkieOutcome?>(null) }

    // The microphone never outlives the page, the screen, or the app being in front.
    DisposableEffect(transmitter) { onDispose { transmitter.release(cancel = true) } }
    LaunchedEffect(active) { if (!active) transmitter.release(cancel = true) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, transmitter) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) transmitter.release(cancel = true)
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
        WalkieMode.CANCEL_ARMED -> colors.error
        WalkieMode.RECEIVING -> talkerColor ?: colors.primary
        else -> if (nearLimit) palette.accentOrange else colors.primary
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
            active = active,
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
        WalkieChannelLine(
            target = target,
            peerCount = peers.size,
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
                    } else {
                        cancelArmed = false
                        outcome = null
                        transmitter.press()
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
