package com.bitchat.android.ui.walkie

import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.MicrophonePermission
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.NearbyOffCard
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.media.VoiceNotePlayback
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.exp

/** How long an outcome ("sent", "canceled") stays on screen before the status returns. */
private const val OUTCOME_VISIBLE_MS = 1_400L

/** After the last sound the tape keeps scrolling this long, so it drains off screen, then rests. */
private const val RIVER_DRAIN_MS = 30_000L

/** Roughly how long a sound stays visible on the tape before it scrolls off the left edge. */
private const val RIVER_VISIBLE_MS = 12_000L

/** A discarded take shows as a grey ghost this long, then fades away over [GHOST_FADE_MS]. */
internal const val GHOST_HOLD_MS = 900L
internal const val GHOST_FADE_MS = 700

/** Level smoothing for the tape: quick to rise with a syllable, slower to fall after it. */
private const val ATTACK_MS = 30f
private const val RELEASE_MS = 140f

/** Each of your takes is its own voice on the tape, so a discarded one can fade on its own. */
private const val TAKE_VOICE_PREFIX = "self:"

/**
 * Tracks the active self-take ID for the walkie waveform strip in Compose snapshot state.
 *
 * Discarding a take records its [WalkieTransmitState.OnAir] instance by reference identity so it is
 * hidden immediately from both composition and the per-frame recording loop, even while
 * [WalkieTransmitter] stays `OnAir` or `Sending` during slow recorder shutdown or stale lifecycle
 * frames replay the discarded state.
 */
internal class WalkieTakeTracker {
    private var lastOnAir by mutableStateOf<WalkieTransmitState.OnAir?>(null, referentialEqualityPolicy())
    private var lastTakeId: String? = null
    private var discardedOnAir by mutableStateOf<WalkieTransmitState.OnAir?>(null, referentialEqualityPolicy())

    fun observe(state: WalkieTransmitState) {
        val onAir = state as? WalkieTransmitState.OnAir ?: return
        if (onAir !== discardedOnAir) {
            if (discardedOnAir != null) discardedOnAir = null
            if (lastOnAir !== onAir) {
                lastOnAir = onAir
                lastTakeId = TAKE_VOICE_PREFIX + onAir.startedAtMs
            }
        }
    }

    fun recordingTake(state: WalkieTransmitState): String? = when (state) {
        is WalkieTransmitState.OnAir -> when {
            state === discardedOnAir -> null
            state === lastOnAir -> lastTakeId
            else -> TAKE_VOICE_PREFIX + state.startedAtMs
        }
        is WalkieTransmitState.Sending -> if (lastOnAir != null) lastTakeId else null
        WalkieTransmitState.Idle, WalkieTransmitState.Starting -> null
    }

    fun discard(liveState: WalkieTransmitState, includeSending: Boolean): String? {
        val active = when (liveState) {
            is WalkieTransmitState.OnAir -> liveState.takeUnless { it === discardedOnAir }
            is WalkieTransmitState.Sending -> if (includeSending) lastOnAir else null
            WalkieTransmitState.Idle, WalkieTransmitState.Starting -> null
        } ?: return null
        val id = if (active === lastOnAir) lastTakeId else TAKE_VOICE_PREFIX + active.startedAtMs
        discardedOnAir = active
        lastOnAir = null
        lastTakeId = null
        return id
    }

    fun consumeFinished(): String? {
        val finished = if (lastOnAir != null) lastTakeId else null
        lastOnAir = null
        lastTakeId = null
        return finished
    }
}

/**
 * The phone's walkie-talkie, styled as a piece of radio hardware.
 *
 * A rail of glass chips across the top switches between `#mesh`, the private groups and every
 * nearby person, a
 * recessed screen shows one shared waveform where each voice draws in its own colour as it is
 * heard (or a radar sweep while no one is in range), and a round transmit puck across the bottom
 * is the talk key. Hold it to talk: audio streams to listeners as it is spoken (when a live route
 * exists) and the finished note lands in that conversation on release, exactly as from the
 * composer's microphone. Slide up off the key before letting go to cancel. Incoming live voice on
 * the tuned channel plays aloud and draws onto the waveform.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun WalkieTalkieSheet(
    target: WalkieTarget,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit
) {
    BitchatBottomSheet(onDismissRequest = onDismiss) {
        WalkieTalkieContent(target, viewModel, accessPrompts, onDismiss)
    }
}

/** The light beside the channel name: a live link, a voice-note-only link, or still looking. */
private enum class LinkLamp { LIVE, NOTE, SEARCHING }

@Composable
fun WalkieTalkieContent(
    initialTarget: WalkieTarget,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val deck = walkieDeckColors()
    val haptics = rememberWalkieHaptics()

    val liveVoice = remember(context) { LiveVoiceManager.getInstance(context) }
    LaunchedEffect(Unit) { VoiceNotePlayback.getInstance(context).pause() }
    val talkers by liveVoice.activeTalkers.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val sessionStates by viewModel.peerSessionStates.collectAsStateWithLifecycle()
    val nicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val isNostrConnected by viewModel.isNostrConnected.collectAsStateWithLifecycle()
    val liveVoiceEnabled = remember(context) { LiveVoicePreferences.isEnabled(context) }

    // The tuned channel. It starts on the conversation the screen was opened from, and survives
    // a light/dark switch (which recreates the screen).
    var target by rememberSaveable(stateSaver = WalkieTargetSaver) { mutableStateOf(initialTarget) }
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val channels = remember(target, connectedPeers, nicknames, groups) {
        WalkieTalkieRules.channels(
            selected = target,
            connectedPeerIDs = connectedPeers,
            myPeerID = viewModel.myPeerID,
            nicknames = nicknames,
            groups = groups.map { WalkieTarget.Group(it.peerID, it.name) }
        )
    }
    val selectedIndex = channels.indexOfFirst { it.channelKey == target.channelKey }.coerceAtLeast(0)
    val channel = channels.getOrElse(selectedIndex) { target }

    val nearbyLabel = stringResource(R.string.section_nearby)
    fun labelOf(c: WalkieTarget): String = when (c) {
        WalkieTarget.PublicMesh -> nearbyLabel
        is WalkieTarget.Direct -> c.displayName
        is WalkieTarget.Group -> c.name
    }
    fun colorOf(c: WalkieTarget): Color = when (c) {
        WalkieTarget.PublicMesh -> palette.action
        is WalkieTarget.Direct -> colorForPeer(PeerIdentity.mesh(c.meshPeerID), palette)
        is WalkieTarget.Group -> palette.action
    }
    val stations = channels.map { c ->
        TunerStation(
            key = c.channelKey,
            label = labelOf(c),
            color = colorOf(c),
            live = WalkieTalkieRules.talkerFor(c, talkers) != null,
            isPrivate = c != WalkieTarget.PublicMesh
        )
    }

    // The chip under the centre of the rail, which runs ahead of the tuned one while dragging.
    // Kept by its key, as someone coming into range moves the others along.
    var focusKey by remember { mutableStateOf(channel.channelKey) }
    LaunchedEffect(channel.channelKey) { focusKey = channel.channelKey }
    val focus = channels.firstOrNull { it.channelKey == focusKey } ?: channel

    // Leaving a group must not retune to the next channel, which would send a hold meant for the
    // group to someone else.
    val tunedGroupID = (channel as? WalkieTarget.Group)?.conversationID
    if (tunedGroupID != null) {
        val isMember = groups.any { it.peerID == tunedGroupID }
        var wasMember by remember(tunedGroupID) { mutableStateOf(isMember) }
        LaunchedEffect(tunedGroupID, isMember) {
            if (wasMember && !isMember) onDismiss() else wasMember = isMember
        }
        LaunchedEffect(tunedGroupID, connectedPeers) {
            viewModel.prepareGroupLiveVoice(tunedGroupID)
        }
    }

    val canStreamLive = remember(channel.channelKey, connectedPeers, sessionStates, groups) {
        viewModel.canStreamLiveVoice(channel.peerIDOrNull)
    }
    val canReachInternet = remember(channel.channelKey, connectedPeers, sessionStates, groups, isNostrConnected) {
        (channel as? WalkieTarget.Group)?.let { viewModel.canReachWalkieOverInternet(it.conversationID) } == true
    }
    val readiness = WalkieTalkieRules.readiness(liveVoiceEnabled, canStreamLive, canReachInternet)
    val nearbyCount = connectedPeers.count { it != viewModel.myPeerID }
    val alone = nearbyCount == 0 && channel is WalkieTarget.PublicMesh
    val channelColor = colorOf(channel)
    val talker = WalkieTalkieRules.talkerFor(channel, talkers)
    val talkerColor = talker?.let { colorForPeer(PeerIdentity.mesh(it.peerID), palette) }
    val talkerLabel = talker?.let { (channel as? WalkieTarget.Direct)?.displayName ?: it.nickname }

    // Only the tuned channel plays aloud while the walkie-talkie is open.
    LaunchedEffect(channel.channelKey) {
        when (val tuned = channel) {
            WalkieTarget.PublicMesh -> liveVoice.tuneWalkie(LiveVoiceScope.PUBLIC_MESH, null)
            is WalkieTarget.Direct -> liveVoice.tuneWalkie(LiveVoiceScope.DIRECT_MESSAGE, tuned.meshPeerID)
            is WalkieTarget.Group -> liveVoice.tuneWalkie(LiveVoiceScope.GROUP, tuned.conversationID)
        }
    }
    DisposableEffect(liveVoice) {
        onDispose { liveVoice.clearWalkieTuning() }
    }

    val micPermission = rememberPermissionRequester(MicrophonePermission)
    val scope = rememberCoroutineScope()
    val transmitter = remember(channel.channelKey) {
        val sendTo = channel.peerIDOrNull
        WalkieTransmitter(
            scope = scope,
            recorderFactory = { viewModel.createVoiceRecorder(sendTo, null).asWalkieRecorder() },
            onSendClip = { clip -> viewModel.sendWalkieVoiceClip(sendTo, null, clip) }
        )
    }
    val transmitState by transmitter.state.collectAsStateWithLifecycle()
    var cancelArmed by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<WalkieOutcome?>(null) }

    // A radio you are holding should not go dark mid-sentence.
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }

    // ---- The shared waveform: one strip per channel, recorded only while it is tuned. ----
    val rivers = remember { HashMap<String, WalkieRiverBuffer>() }
    val river = rivers.getOrPut(channel.channelKey) { WalkieRiverBuffer() }
    val riverStyles = remember { HashMap<String, RiverVoiceStyle>() }

    // The take on air now, or the last one until its outcome arrives.
    val takeTracker = remember(transmitter) { WalkieTakeTracker() }
    val currentTake = takeTracker.recordingTake(transmitState)

    // Thrown-away takes: grey ghosts fading out (1 to 0), then wiped from the tape.
    val ghosts = remember { mutableStateMapOf<String, Float>() }
    fun discardTake(voice: String) {
        if (voice in ghosts) return
        ghosts[voice] = 1f
        scope.launch {
            delay(GHOST_HOLD_MS)
            animate(1f, 0f, animationSpec = tween(GHOST_FADE_MS)) { value, _ -> ghosts[voice] = value }
            rivers.values.forEach { it.erase(it.voiceId(voice)) }
            ghosts.remove(voice)
        }
    }

    // Never leave the microphone open behind a closed sheet, a retuned channel, a paused/backgrounded
    // app, or a locked screen: cancel silently and discard any interrupted take from the waveform.
    fun cancelActiveTake() {
        takeTracker.discard(transmitter.state.value, includeSending = true)?.let(::discardTake)
        transmitter.cancel()
    }
    DisposableEffect(transmitter) {
        onDispose { cancelActiveTake() }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, transmitter) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                cancelActiveTake()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Takes with nothing to show for them: they fade as they are, then are wiped as well.
    val fading = remember { mutableStateMapOf<String, Float>() }
    fun eraseTake(voice: String) {
        if (voice in ghosts || voice in fading) return
        fading[voice] = 1f
        scope.launch {
            animate(1f, 0f, animationSpec = tween(BitchatMotion.STANDARD_MS)) { value, _ -> fading[voice] = value }
            rivers.values.forEach { it.erase(it.voiceId(voice)) }
            fading.remove(voice)
        }
    }

    // Outcome feedback: a haptic now, a ripple or a shake on the key, and a short-lived status.
    // A hold too short to send leaves no words and no trace on the tape, only the double tick.
    val sentPulse = remember { Animatable(1f) }
    val shake = remember { Animatable(0f) }
    LaunchedEffect(transmitter) {
        transmitter.outcomes.collectLatest { result ->
            val finished = takeTracker.consumeFinished()
            outcome = result.takeUnless { it == WalkieOutcome.TOO_SHORT }
            when (result) {
                WalkieOutcome.SENT, WalkieOutcome.SENT_AT_LIMIT -> {
                    haptics.perform(WalkieHaptic.SENT)
                    launch {
                        sentPulse.snapTo(0f)
                        sentPulse.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
                    }
                }
                WalkieOutcome.CANCELED -> {
                    haptics.perform(WalkieHaptic.REJECT)
                    finished?.let(::discardTake)
                }
                WalkieOutcome.TOO_SHORT, WalkieOutcome.FAILED -> {
                    haptics.perform(WalkieHaptic.REJECT)
                    finished?.let(::eraseTake)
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

    // Elapsed time drives the time ring every frame, but the readouts change only once a second.
    var elapsedMs by remember { mutableLongStateOf(0L) }
    val onAir = transmitState as? WalkieTransmitState.OnAir
    LaunchedEffect(onAir?.startedAtMs) {
        if (onAir == null) return@LaunchedEffect
        // The second half of the key's two-stage feel: the microphone is open now.
        haptics.perform(WalkieHaptic.MIC_OPEN)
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
    val keyMode = when {
        transmitState is WalkieTransmitState.Sending -> KeyMode.SENDING
        transmitState is WalkieTransmitState.OnAir && cancelArmed -> KeyMode.CANCEL_ARMED
        transmitState is WalkieTransmitState.OnAir -> KeyMode.ON_AIR
        else -> KeyMode.IDLE
    }
    val elapsedSeconds by remember { derivedStateOf { elapsedMs / 1_000L } }
    val pastWarning by remember { derivedStateOf { WalkieTalkieRules.isNearLimit(elapsedMs) } }
    val nearLimit = keyMode == KeyMode.ON_AIR && pastWarning
    val accent = when {
        keyMode == KeyMode.CANCEL_ARMED -> colorScheme.error
        // In Paper the key records in red, like the message field; in Matrix it is the channel.
        deck.isFlat -> palette.accentRed
        nearLimit -> palette.accentOrange
        else -> channelColor
    }

    // The squelch opening: someone starts talking on the tuned channel while we listen.
    val latestTransmitting by rememberUpdatedState(isTransmitting)
    LaunchedEffect(talker?.peerID, channel.channelKey) {
        if (talker != null && !latestTransmitting) haptics.perform(WalkieHaptic.INCOMING)
    }
    // And a softer one of the same when someone comes into range.
    val lastNearby = remember { intArrayOf(nearbyCount) }
    LaunchedEffect(nearbyCount) {
        if (nearbyCount > lastNearby[0] && !latestTransmitting) haptics.perform(WalkieHaptic.INCOMING)
        lastNearby[0] = nearbyCount
    }

    val youLabel = stringResource(R.string.walkie_you)
    val talkerVoice = talker?.let { "peer:" + it.peerID.lowercase(Locale.ROOT) }
    SideEffect {
        takeTracker.observe(transmitter.state.value)
        if (isTransmitting && currentTake != null) {
            // Your take turns red while letting go would throw it away.
            riverStyles[currentTake] = RiverVoiceStyle(if (cancelArmed) colorScheme.error else palette.accentOrange, youLabel)
        }
        if (talkerVoice != null && talkerColor != null && talkerLabel != null) {
            riverStyles[talkerVoice] = RiverVoiceStyle(talkerColor, talkerLabel)
        }
    }
    val ghostColor = deck.ghost
    val styleOf: (String) -> RiverVoiceStyle? = remember(ghostColor, youLabel) {
        { voice ->
            val fade = ghosts[voice]
            if (fade != null) {
                RiverVoiceStyle(ghostColor, youLabel, ghost = true, alpha = fade)
            } else {
                riverStyles[voice]?.let { style -> fading[voice]?.let { style.copy(alpha = it) } ?: style }
            }
        }
    }

    var frameMs by remember { mutableLongStateOf(0L) }
    val latestTalkerVoice by rememberUpdatedState(talkerVoice)
    val riverActive = isTransmitting || talker != null
    LaunchedEffect(river, transmitter, riverActive) {
        var self = 0f
        var peer = 0f
        var last = 0L
        var lastSelf: String? = null
        var lastVoice: String? = null
        while (isActive) {
            val now = withFrameMillis { it }
            val dt = if (last == 0L) 16f else (now - last).coerceIn(1L, 100L).toFloat()
            val liveState = transmitter.state.value
            takeTracker.observe(liveState)
            val selfVoice = takeTracker.recordingTake(liveState)
            val voice = latestTalkerVoice
            self = smoothLevel(self, if (selfVoice != null) transmitter.micLevel.value else 0f, dt)
            peer = smoothLevel(peer, if (voice != null) liveVoice.playbackLevel.value else 0f, dt)
            // A voice that was already on at the last frame covers every column since then.
            if (selfVoice != null) {
                val id = river.voiceId(selfVoice)
                if (selfVoice == lastSelf && last != 0L) river.recordSpan(last, now, id, self) else river.record(now, id, self)
            }
            if (voice != null) {
                val id = river.voiceId(voice)
                if (voice == lastVoice && last != 0L) river.recordSpan(last, now, id, peer) else river.record(now, id, peer)
            }
            river.advance(now)
            lastSelf = selfVoice
            lastVoice = voice
            last = now
            frameMs = now
            if (!riverActive && river.isQuiet(now, RIVER_DRAIN_MS)) break
        }
    }
    val nowColor by animatePaperColorAsState(
        targetValue = when {
            keyMode == KeyMode.CANCEL_ARMED -> colorScheme.error
            isTransmitting -> palette.accentOrange
            talkerColor != null -> talkerColor
            else -> deck.tickMajor
        },
        animationSpec = tween(240),
        label = "walkieNowColor"
    )

    // While no one is in range the screen is a radar; it steps back behind anything on the tape.
    val tapeShowing by remember(river) { derivedStateOf { !river.isQuiet(frameMs, RIVER_VISIBLE_MS) } }
    val access by accessPrompts.state.collectAsStateWithLifecycle()
    // With nearby chat off nothing is being looked for, and the card above says so.
    val isSearching = alone && access.nearby == NearbyStatus.READY
    val radarTarget = when {
        !isSearching -> 0f
        isTransmitting || tapeShowing -> 0.12f
        else -> 1f
    }
    val radarAlpha by animateFloatAsState(radarTarget, tween(600, easing = FastOutSlowInEasing), label = "walkieRadarAlpha")
    val showAloneCopy = isSearching && !isTransmitting && !tapeShowing && outcome == null
    val aloneShown by animateFloatAsState(
        targetValue = if (showAloneCopy) 1f else 0f,
        animationSpec = tween(if (showAloneCopy) 420 else 180, easing = FastOutSlowInEasing),
        label = "walkieAloneCopy"
    )

    // ---- Words: each thing is said once. The screen says what is happening; the key shows time. ----
    val holdLabel = stringResource(R.string.walkie_hold_to_talk)
    val headline: Pair<String, Color>? = when {
        keyMode == KeyMode.CANCEL_ARMED -> stringResource(R.string.walkie_release_to_cancel) to colorScheme.error
        // The 300 ms tail after release: too short to read, so the screen stays quiet.
        keyMode == KeyMode.SENDING -> null
        keyMode == KeyMode.ON_AIR -> stringResource(
            if (isLive || readiness == WalkieReadiness.INTERNET) R.string.walkie_on_air else R.string.walkie_recording
        ) to colorScheme.onSurface
        outcome != null -> outcomeText(outcome!!, palette.accentGreen, colorScheme.error)
        talkerLabel != null -> stringResource(R.string.walkie_talking, talkerLabel) to (talkerColor ?: palette.accentGreen)
        alone -> null
        // Streaming live is the normal case and needs no words; only say so when it will not.
        readiness == WalkieReadiness.VOICE_NOTE ->
            stringResource(R.string.walkie_ready_voice_note) to colorScheme.onSurfaceVariant
        readiness == WalkieReadiness.LIVE_OFF ->
            stringResource(R.string.walkie_ready_live_off) to colorScheme.onSurfaceVariant
        else -> null
    }
    val lamp = when {
        keyMode == KeyMode.ON_AIR -> accent
        keyMode == KeyMode.IDLE && outcome == null && talker != null -> talkerColor
        else -> null
    }
    val statusEnd = when {
        keyMode == KeyMode.ON_AIR -> stringResource(R.string.walkie_hint_slide_cancel)
        else -> ""
    }
    val locale = LocalConfiguration.current.locales[0]
    val elapsedLabel = WalkieTalkieRules.clockLabel(elapsedSeconds * 1_000L)
    val remainingLabel = WalkieTalkieRules.clockLabel(
        (WalkieTalkieRules.MAX_TRANSMISSION_MS - elapsedSeconds * 1_000L).coerceAtLeast(0L)
    )
    val startReadout = if (isTransmitting) {
        KeyReadout(value = elapsedLabel, caption = "")
    } else {
        KeyReadout(value = "", caption = "")
    }
    // The countdown appears only for the last ten seconds, when it matters.
    val endReadout = if (isTransmitting && pastWarning) {
        KeyReadout(remainingLabel, caption = "")
    } else {
        KeyReadout(value = "", caption = "")
    }

    Column(modifier = Modifier.fillMaxSize()) {
        BitchatSheetTopBar(
            onClose = onDismiss,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    PaperRowIcon(iconRes = R.drawable.ic_spec_walkie_talkie, tint = palette.action)
                    BitchatSheetTitle(text = stringResource(R.string.walkie_title))
                }
            }
        )
        NearbyOffCard(accessPrompts, Modifier.padding(horizontal = PaperSpacing.Screen, vertical = 8.dp))
        WalkieTuner(
            stations = stations,
            selectedIndex = selectedIndex,
            enabled = !isTransmitting,
            // Its placeholders stand where the chips beside `#mesh` would be.
            searching = alone && channels.size == 1,
            haptics = haptics,
            colors = deck,
            onSelect = { index ->
                channels.getOrNull(index)?.let {
                    target = it
                    outcome = null
                }
            },
            onFocus = { index -> channels.getOrNull(index)?.let { focusKey = it.channelKey } },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        )
        ChannelLine(
            name = labelOf(focus),
            color = colorOf(focus),
            isPrivate = focus != WalkieTarget.PublicMesh,
            detail = when (focus) {
                is WalkieTarget.Direct -> ""
                is WalkieTarget.Group -> {
                    val meshCount = remember(focus.conversationID, connectedPeers, sessionStates, groups) {
                        viewModel.groupLiveListenerCount(focus.conversationID)
                    }
                    val internetOnlyCount = remember(
                        focus.conversationID,
                        connectedPeers,
                        sessionStates,
                        groups,
                        isNostrConnected
                    ) {
                        viewModel.groupInternetOnlyListenerCount(focus.conversationID)
                    }
                    when {
                        meshCount > 0 && internetOnlyCount > 0 -> stringResource(
                            R.string.walkie_nearby_and_online_count,
                            meshCount,
                            internetOnlyCount
                        )
                        meshCount == 0 && internetOnlyCount > 0 -> stringResource(
                            R.string.walkie_online_count,
                            internetOnlyCount
                        )
                        else -> stringResource(R.string.walkie_nearby_count, meshCount)
                    }
                }
                WalkieTarget.PublicMesh ->
                    if (alone) "" else stringResource(R.string.walkie_nearby_count, nearbyCount)
            },
            lamp = when {
                alone -> LinkLamp.SEARCHING
                readiness == WalkieReadiness.LIVE || readiness == WalkieReadiness.INTERNET -> LinkLamp.LIVE
                else -> LinkLamp.NOTE
            },
            // The chip already names the tuned channel; the name only appears while dragging,
            // previewing where the rail will land.
            showName = !alone && focus != target
        )

        Spacer(Modifier.height(12.dp))
        var aloneCopyHeight by remember { mutableIntStateOf(0) }
        WalkieScreen(
            colors = deck,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = PaperSpacing.Screen)
        ) {
            if (radarAlpha > 0.01f) {
                WalkieRadar(
                    alpha = { radarAlpha },
                    beam = palette.instrument,
                    you = palette.accentOrange,
                    isFlat = deck.isFlat,
                    modifier = Modifier.fillMaxSize(),
                    wordsHeight = { aloneCopyHeight }
                )
            }
            Column(Modifier.fillMaxSize()) {
                ScreenStatus(headline = headline, lamp = lamp, end = statusEnd)
                Crossfade(
                    targetState = river,
                    animationSpec = tween(BitchatMotion.STANDARD_MS),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    label = "walkieRiver"
                ) { tape ->
                    WalkieRiver(
                        buffer = tape,
                        styleOf = styleOf,
                        frameTimeMs = { frameMs },
                        nowColor = { nowColor },
                        colors = deck,
                        modifier = Modifier.fillMaxSize(),
                        idleAlpha = { 1f - radarAlpha * 0.85f }
                    )
                }
            }
            if (aloneShown > 0.01f) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { aloneCopyHeight = it.height }
                        .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp)
                        .graphicsLayer {
                            alpha = aloneShown
                            translationY = (1f - aloneShown) * 12.dp.toPx()
                        }
                ) {
                    AloneCopy()
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        WalkieKey(
            mode = keyMode,
            accent = accent,
            level = transmitter.micLevel,
            progress = { WalkieTalkieRules.progress(elapsedMs) },
            start = startReadout,
            end = endReadout,
            hint = holdLabel.uppercase(locale),
            sentPulse = { sentPulse.value },
            shakeOffset = { shake.value },
            colors = deck,
            haptics = haptics,
            a11yLabel = holdLabel,
            a11yOnAir = stringResource(R.string.walkie_on_air),
            a11yTalk = stringResource(R.string.walkie_a11y_talk),
            a11ySend = stringResource(R.string.walkie_a11y_send),
            onPress = {
                if (!micPermission.isGranted) {
                    micPermission.request()
                    false
                } else {
                    outcome = null
                    transmitter.press()
                }
            },
            onCancelArmedChange = { armed ->
                cancelArmed = armed
                haptics.perform(if (armed) WalkieHaptic.CANCEL_ARMED else WalkieHaptic.CANCEL_DISARMED)
            },
            onRelease = { cancel ->
                // Grey the take out the moment it is let go, before the recorder has even stopped.
                if (cancel) takeTracker.discard(transmitter.state.value, includeSending = false)?.let(::discardTake)
                transmitter.release(cancel)
            },
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Spacer(Modifier.height(16.dp))
    }
}

private fun smoothLevel(current: Float, target: Float, dtMs: Float): Float {
    val tau = if (target > current) ATTACK_MS else RELEASE_MS
    return current + (target - current) * (1f - exp(-dtMs / tau))
}

@Composable
private fun outcomeText(
    outcome: WalkieOutcome,
    good: Color,
    error: Color
): Pair<String, Color>? = when (outcome) {
    WalkieOutcome.SENT -> stringResource(R.string.walkie_sent) to good
    WalkieOutcome.SENT_AT_LIMIT -> stringResource(R.string.walkie_sent_at_limit) to good
    // The ghosted take says it was thrown away; a hold that was too short leaves no trace.
    WalkieOutcome.CANCELED, WalkieOutcome.TOO_SHORT -> null
    WalkieOutcome.FAILED -> stringResource(R.string.walkie_failed) to error
}

/** What the empty state is waiting for, and how to end it; the radar says the rest. */
@Composable
private fun AloneCopy() {
    val colorScheme = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.walkie_alone_title),
            fontFamily = walkieDeckColors().nameFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.walkie_alone_hint),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp).widthIn(max = 280.dp)
        )
    }
}

/**
 * "● detail" under the rail: a link lamp and, for #mesh, how many people are nearby. While the rail
 * is dragged the name of the chip under the centre appears, so you can read where you will land
 * before letting go. A lamp with no words beside it would say nothing, so while no one is around
 * the line stays empty and the screen above does the telling.
 */
@Composable
private fun ChannelLine(
    name: String,
    color: Color,
    isPrivate: Boolean,
    detail: String,
    lamp: LinkLamp,
    showName: Boolean
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val tertiary = palette.inkFaint
    val dotColor by animatePaperColorAsState(
        targetValue = when (lamp) {
            LinkLamp.LIVE -> palette.accentGreen
            LinkLamp.SEARCHING -> palette.accentOrange
            LinkLamp.NOTE -> tertiary
        },
        animationSpec = tween(180),
        label = "walkieLinkDot"
    )
    val pulse = rememberInfiniteTransition(label = "walkieLinkPulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = if (lamp == LinkLamp.NOTE) 1f else 0.35f,
        animationSpec = infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "walkieLinkDotAlpha"
    )
    val style = MaterialTheme.typography.labelSmall
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .heightIn(min = 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperReveal(visible = showName || detail.isNotEmpty(), style = PaperRevealStyle.Inline) {
            Box(
                Modifier
                    .padding(end = 8.dp)
                    .size(6.dp)
                    .graphicsLayer { alpha = dotAlpha }
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
        PaperReveal(Triple(name, color, isPrivate).takeIf { showName }, style = PaperRevealStyle.Inline) { shown ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(
                    targetState = shown,
                    transitionSpec = {
                        (fadeIn(tween(160)) + slideInVertically(tween(160)) { it / 2 }) togetherWith
                            (fadeOut(tween(100)) + slideOutVertically(tween(100)) { -it / 2 }) using
                            SizeTransform(clip = false)
                    },
                    label = "walkieChannelName"
                ) { (label, tint, locked) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = label,
                            style = style,
                            fontFamily = walkieDeckColors().nameFont,
                            fontWeight = FontWeight.SemiBold,
                            color = tint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (locked) {
                            Spacer(Modifier.width(4.dp))
                            Canvas(Modifier.size(8.dp, 10.dp)) {
                                drawLock(
                                    tertiary,
                                    left = (size.width - 7.dp.toPx()) / 2f,
                                    centerY = size.height / 2f + 1.dp.toPx()
                                )
                            }
                        }
                    }
                }
                PaperReveal(visible = detail.isNotEmpty(), style = PaperRevealStyle.Inline) {
                    Text(" · ", style = style, fontFamily = BitchatFontFamily, color = tertiary)
                }
            }
        }
        AnimatedContent(
            targetState = detail,
            transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(100)) },
            label = "walkieChannelDetail"
        ) { text ->
            Text(
                text = text,
                style = style,
                fontFamily = BitchatFontFamily,
                color = tertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * The instrument screen: a panel recessed into the sheet, shaded at its top lip, with faint
 * scanlines and a thin lit rim, like the display on a radio.
 */
@Composable
private fun WalkieScreen(
    colors: WalkieDeckColors,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                val radius = CornerRadius(20.dp.toPx())
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(colors.screenTop, colors.screenBottom)),
                    cornerRadius = radius
                )
                if (colors.isFlat) {
                    drawRoundRect(color = colors.screenRim, cornerRadius = radius, style = Stroke(width = 1.dp.toPx()))
                    return@drawBehind
                }
                // A soft pool of light off-centre, as if the panel were lit from behind.
                drawRect(
                    brush = Brush.radialGradient(
                        listOf(colors.screenRim.copy(alpha = colors.screenRim.alpha * 0.6f), Color.Transparent),
                        center = Offset(size.width * 0.7f, size.height * 0.5f),
                        radius = size.maxDimension * 0.7f
                    )
                )
                var y = 0f
                val gap = 3.dp.toPx()
                while (y < size.height) {
                    drawRect(colors.scanline, topLeft = Offset(0f, y), size = Size(size.width, 1f))
                    y += gap
                }
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to colors.screenShadow,
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = 18.dp.toPx()
                    ),
                    size = Size(size.width, 18.dp.toPx())
                )
                drawRoundRect(color = colors.screenRim, cornerRadius = radius, style = Stroke(width = 1.dp.toPx()))
            },
        content = content
    )
}

/** The screen's top line: what is happening now, with a small hint or state on the right. */
@Composable
private fun ScreenStatus(headline: Pair<String, Color>?, lamp: Color?, end: String) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 2.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically
    ) {
        AnimatedContent(
            targetState = headline to lamp,
            contentAlignment = Alignment.CenterStart,
            transitionSpec = {
                (fadeIn(tween(180)) + slideInVertically(tween(180, easing = FastOutSlowInEasing)) { it / 3 }) togetherWith
                    (fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 3 }) using
                    SizeTransform(clip = false)
            },
            modifier = Modifier.weight(1f),
            label = "walkieHeadline"
        ) { (line, light) ->
            if (line != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (light != null) {
                        BlinkingDot(light)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        text = line.first,
                        fontFamily = walkieDeckColors().nameFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = line.second,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        // A plain crossfade: AnimatedContent's size animation could leave the hint clipped
        // at a narrower width than the text needs.
        Crossfade(targetState = end, animationSpec = tween(180), label = "walkieStatusEnd") { text ->
            Text(
                text = text,
                fontFamily = BitchatFontFamily,
                fontSize = 10.sp,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * Saves the tuned channel as plain strings: `[]` for `#mesh`, `[conversationID, name]` for a group,
 * `[peerID, meshPeerID, name]` for a DM.
 */
private val WalkieTargetSaver = listSaver<WalkieTarget, String>(
    save = { t ->
        when (t) {
            WalkieTarget.PublicMesh -> emptyList()
            is WalkieTarget.Direct -> listOf(t.peerID, t.meshPeerID, t.displayName)
            is WalkieTarget.Group -> listOf(t.conversationID, t.name)
        }
    },
    restore = { v ->
        when (v.size) {
            3 -> WalkieTarget.Direct(peerID = v[0], meshPeerID = v[1], displayName = v[2])
            2 -> WalkieTarget.Group(conversationID = v[0], name = v[1])
            else -> WalkieTarget.PublicMesh
        }
    }
)

/** A small lamp that blinks, like the tally light on a studio door. */
@Composable
private fun BlinkingDot(color: Color) {
    val blink = rememberInfiniteTransition(label = "walkieBlink")
    val alpha by blink.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(600, easing = LinearEasing), RepeatMode.Reverse),
        label = "walkieBlinkAlpha"
    )
    Box(
        Modifier
            .size(7.dp)
            .graphicsLayer { this.alpha = alpha }
            .clip(CircleShape)
            .background(color)
    )
}
