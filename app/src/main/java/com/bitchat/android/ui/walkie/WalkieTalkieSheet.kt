package com.bitchat.android.ui.walkie

import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.MicrophonePermission
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.NearbyOffCard
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.media.VoiceNotePlayback
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/** How long an outcome ("sent", "canceled") stays on screen before the status returns. */
private const val OUTCOME_VISIBLE_MS = 1_400L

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
    var focusIndex by remember { mutableIntStateOf(selectedIndex) }
    LaunchedEffect(selectedIndex) { focusIndex = selectedIndex }
    val focus = channels.getOrElse(focusIndex) { channel }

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
    val hold = remember { WalkieHoldState() }

    // Never leave the microphone open behind a closed sheet or a retuned channel.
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

    // ---- The shared waveform ----
    val tape = remember { WalkieTape(scope) }
    val river = tape.riverOf(channel.channelKey)
    (transmitState as? WalkieTransmitState.OnAir)?.let { tape.startTake(it.startedAtMs) }
    val currentTake = tape.currentTake

    // Outcome feedback: a haptic now, a ripple or a shake on the key, and a short-lived status.
    // A hold too short to send leaves no words and no trace on the tape, only the double tick.
    LaunchedEffect(transmitter) {
        tape.finishTake()
        transmitter.outcomes.collectLatest { result ->
            val finished = tape.finishTake()
            hold.outcome = result.takeUnless { it == WalkieOutcome.TOO_SHORT }
            when (result) {
                WalkieOutcome.SENT, WalkieOutcome.SENT_AT_LIMIT -> {
                    haptics.perform(WalkieHaptic.SENT)
                    launch {
                        hold.sentPulse.snapTo(0f)
                        hold.sentPulse.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
                    }
                }
                WalkieOutcome.CANCELED -> {
                    haptics.perform(WalkieHaptic.REJECT)
                    finished?.let(tape::discardTake)
                }
                WalkieOutcome.TOO_SHORT, WalkieOutcome.FAILED -> {
                    haptics.perform(WalkieHaptic.REJECT)
                    finished?.let(tape::eraseTake)
                    launch {
                        hold.shake.snapTo(0f)
                        hold.shake.animateTo(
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
            hold.outcome = null
        }
    }

    val onAir = transmitState as? WalkieTransmitState.OnAir
    LaunchedEffect(onAir?.startedAtMs) {
        if (onAir == null) return@LaunchedEffect
        // The second half of the key's two-stage feel: the microphone is open now.
        haptics.perform(WalkieHaptic.MIC_OPEN)
        while (isActive) {
            withFrameMillis { hold.elapsedMs = System.currentTimeMillis() - onAir.startedAtMs }
        }
    }
    LaunchedEffect(transmitState) {
        if (transmitState == WalkieTransmitState.Idle) {
            hold.cancelArmed = false
            hold.elapsedMs = 0L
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
        transmitState is WalkieTransmitState.OnAir && hold.cancelArmed -> KeyMode.CANCEL_ARMED
        transmitState is WalkieTransmitState.OnAir -> KeyMode.ON_AIR
        else -> KeyMode.IDLE
    }
    val nearLimit = keyMode == KeyMode.ON_AIR && hold.pastWarning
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
        if (isTransmitting && currentTake != null) {
            // Your take turns red while letting go would throw it away.
            tape.setStyle(
                currentTake,
                RiverVoiceStyle(if (hold.cancelArmed) colorScheme.error else palette.accentOrange, youLabel)
            )
        }
        if (talkerVoice != null && talkerColor != null && talkerLabel != null) {
            tape.setStyle(talkerVoice, RiverVoiceStyle(talkerColor, talkerLabel))
        }
    }
    val ghostColor = deck.ghost
    val styleOf: (String) -> RiverVoiceStyle? = remember(ghostColor, youLabel) {
        { voice -> tape.styleOf(voice, ghostColor, youLabel) }
    }

    val latestTalkerVoice by rememberUpdatedState(talkerVoice)
    val latestTake by rememberUpdatedState(currentTake)
    val latestSpeaking by rememberUpdatedState(
        transmitState is WalkieTransmitState.OnAir || transmitState is WalkieTransmitState.Sending
    )
    val latestTransmitter by rememberUpdatedState(transmitter)
    val riverActive = isTransmitting || talker != null
    LaunchedEffect(river, riverActive) {
        tape.record(
            river = river,
            active = riverActive,
            ownVoice = { if (latestSpeaking) latestTake else null },
            ownLevel = { latestTransmitter.micLevel.value },
            peerVoice = { latestTalkerVoice },
            peerLevel = { liveVoice.playbackLevel.value }
        )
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
    val tapeShowing by remember(river) { derivedStateOf { tape.isShowing(river) } }
    val access by accessPrompts.state.collectAsStateWithLifecycle()
    // With nearby chat off nothing is being looked for, and the card above says so.
    val isSearching = alone && access.nearby == NearbyStatus.READY
    val radarTarget = when {
        !isSearching -> 0f
        isTransmitting || tapeShowing -> 0.12f
        else -> 1f
    }
    val radarAlpha by animateFloatAsState(radarTarget, tween(600, easing = FastOutSlowInEasing), label = "walkieRadarAlpha")
    val showAloneCopy = isSearching && !isTransmitting && !tapeShowing && hold.outcome == null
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
        hold.outcome != null -> outcomeText(hold.outcome!!, palette.accentGreen, colorScheme.error)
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
        keyMode == KeyMode.IDLE && hold.outcome == null && talker != null -> talkerColor
        else -> null
    }
    val statusEnd = when {
        keyMode == KeyMode.ON_AIR -> stringResource(R.string.walkie_hint_slide_cancel)
        else -> ""
    }
    val locale = LocalConfiguration.current.locales[0]
    val elapsedLabel = WalkieTalkieRules.clockLabel(hold.elapsedSeconds * 1_000L)
    val remainingLabel = WalkieTalkieRules.clockLabel(
        (WalkieTalkieRules.MAX_TRANSMISSION_MS - hold.elapsedSeconds * 1_000L).coerceAtLeast(0L)
    )
    val startReadout = if (isTransmitting) {
        KeyReadout(value = elapsedLabel, caption = "")
    } else {
        KeyReadout(value = "", caption = "")
    }
    // The countdown appears only for the last ten seconds, when it matters.
    val endReadout = if (isTransmitting && hold.pastWarning) {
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
                    hold.outcome = null
                }
            },
            onFocus = { focusIndex = it },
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
                WalkieRiver(
                    buffer = river,
                    styleOf = styleOf,
                    frameTimeMs = { tape.frameMs },
                    nowColor = { nowColor },
                    colors = deck,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    idleAlpha = { 1f - radarAlpha * 0.85f }
                )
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
            progress = { WalkieTalkieRules.progress(hold.elapsedMs) },
            start = startReadout,
            end = endReadout,
            hint = holdLabel.uppercase(locale),
            sentPulse = { hold.sentPulse.value },
            shakeOffset = { hold.shake.value },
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
                    hold.outcome = null
                    transmitter.press()
                }
            },
            onCancelArmedChange = { armed ->
                hold.cancelArmed = armed
                haptics.perform(if (armed) WalkieHaptic.CANCEL_ARMED else WalkieHaptic.CANCEL_DISARMED)
            },
            onRelease = { cancel ->
                // Grey the take out the moment it is let go, before the recorder has even stopped.
                if (cancel && transmitState is WalkieTransmitState.OnAir) tape.currentTake?.let(tape::discardTake)
                transmitter.release(cancel)
            },
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Spacer(Modifier.height(16.dp))
    }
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
