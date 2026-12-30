package com.bitchat.watch.ui.walkie

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.walkie.WalkieReadiness
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.features.walkie.WalkieTransmitter
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlin.math.min

/** Share of the display's short side the talk pad takes. */
private const val PAD_FRACTION = 0.44f

/** Vertical centre of the pad, as a share of the display height; the status lines sit below it. */
private const val PAD_CENTER_Y = 0.49f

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
    val palette = LocalPaperPalette.current
    val colors = MaterialTheme.colorScheme

    val liveVoice = remember(context) { LiveVoiceManager.getInstance(context) }
    val talkers by liveVoice.activeTalkers.collectAsState()
    val peers by AppStateStore.peers.collectAsState()
    // Re-read on (re)activation: the switch lives on the menu page beside this one.
    val liveEnabled = remember(active) { LiveVoicePreferences.isEnabled(context) }
    val groupListeners = rememberGroupListeners(target, active)
    val canStreamLive =
        canStreamWalkieLiveTo(target, active, hasPeers = peers.isNotEmpty(), groupListeners = groupListeners)
    val readiness = WalkieTalkieRules.readiness(liveEnabled, canStreamLive)
    val talker = WalkieTalkieRules.talkerFor(target, talkers)
    val talkerColor = talker?.let { colorForPeer(PeerIdentity.mesh(it.peerID), palette) }
    val talkerLabel = talker?.let { (target as? WalkieTarget.Direct)?.displayName ?: it.nickname }

    val transmitter = rememberWalkieTransmitter(target, hasPeers = peers.isNotEmpty())
    val transmitState by transmitter.state.collectAsState()
    val hold = remember { WalkieHoldState() }

    CloseMicrophoneWhenAway(transmitter, active)
    if (active) {
        KeepWalkieScreenOn()
        if (target is WalkieTarget.Group) GroupWalkieConversationClaim(target.conversationID, liveVoice)
        if (target is WalkieTarget.Direct) DirectWalkieConversationClaim(target.peerID, liveVoice)
    }
    WalkieOutcomeFeedback(transmitter, hold)
    WalkieHoldClock(transmitState, hold)

    val isLive = WalkieTalkieRules.isStreamingLive(transmitState)
    val mode = hold.mode(transmitState, someoneTalking = talker != null)
    val nearLimit = mode == WalkieMode.ON_AIR && hold.pastWarning
    val accent = when (mode) {
        // Talking is red already, so leaving it takes the red away.
        WalkieMode.CANCEL_ARMED -> palette.inkFaint
        WalkieMode.RECEIVING -> talkerColor ?: palette.ink
        WalkieMode.ON_AIR -> if (nearLimit) palette.accentOrange else palette.accentRed
        else -> palette.ink
    }

    val microphoneAllowed = rememberMicrophonePermission()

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
            progress = { WalkieTalkieRules.progress(hold.elapsedMs) },
            sentPulse = { hold.sentPulse.value },
        )

        // Top: where the voice goes, or the one gesture that is not obvious while holding.
        WalkieChannelLine(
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

        // No "gesture owned" signal to the pager or swipe-back: the pad consumes its whole hold, so
        // neither can start a drag under it, and flipping their swipe switch mid-hold would reset
        // the pointer stream and end the hold early.
        WalkieHoldPad(
            target = target,
            active = active,
            mode = mode,
            accent = accent,
            diameter = padDiameter,
            transmitter = transmitter,
            hold = hold,
            microphoneAllowed = microphoneAllowed,
            modifier = Modifier.offset(y = padCenterY - padDiameter / 2),
        )

        WalkieStatus(
            mode = mode,
            isLive = isLive,
            readiness = readiness,
            isGroup = target is WalkieTarget.Group,
            talkerLabel = talkerLabel,
            talkerColor = talkerColor,
            outcome = hold.outcome,
            elapsedMs = hold.elapsedSeconds * 1_000L,
            accent = accent,
            modifier = Modifier
                .offset(y = padCenterY + padDiameter / 2 + (shortSide * 0.04f).dp)
                .fillMaxWidth(0.78f),
        )
    }
}
