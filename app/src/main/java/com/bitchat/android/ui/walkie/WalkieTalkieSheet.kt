package com.bitchat.android.ui.walkie

import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.features.walkie.WalkieTransmitState
import com.bitchat.android.features.walkie.channelKey
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.MicrophonePermission
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.chat.NearbyOffCard
import com.bitchat.android.ui.media.VoiceNotePlayback
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * The phone's walkie-talkie, styled as a piece of radio hardware.
 *
 * A rail of glass chips across the top switches between `#mesh`, the private groups and every
 * nearby person, a recessed screen shows one shared waveform where each voice draws in its own
 * colour as it is heard (or a radar sweep while no one is in range), and a round transmit puck
 * across the bottom is the talk key. Hold it to talk: audio streams to listeners as it is spoken
 * (when a live route exists) and the finished note lands in that conversation on release, exactly
 * as from the composer's microphone. Slide up off the key before letting go to cancel. Incoming
 * live voice on the tuned channel plays aloud and draws onto the waveform.
 */
@Composable
fun WalkieTalkieContent(
    initialTarget: WalkieTarget,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val deck = walkieDeckColors()
    val haptics = rememberWalkieHaptics()

    val liveVoice = remember(context) { LiveVoiceManager.getInstance(context) }
    LaunchedEffect(Unit) { VoiceNotePlayback.getInstance(context).pause() }
    val around = collectWalkieSurroundings(viewModel, liveVoice)
    val liveVoiceEnabled = remember(context) { LiveVoicePreferences.isEnabled(context) }

    // The tuned channel. It starts on the conversation the screen was opened from, and survives
    // a light/dark switch (which recreates the screen).
    var target by rememberSaveable(stateSaver = WalkieTargetSaver) { mutableStateOf(initialTarget) }
    val channels = rememberWalkieChannels(target, around, viewModel)
    val selectedIndex = channels.indexOfFirst { it.channelKey == target.channelKey }.coerceAtLeast(0)
    val channel = channels.getOrElse(selectedIndex) { target }

    // The chip under the centre of the rail, which runs ahead of the tuned one while dragging.
    // Kept by its key, as someone coming into range moves the others along.
    var focusKey by remember { mutableStateOf(channel.channelKey) }
    LaunchedEffect(channel.channelKey) { focusKey = channel.channelKey }
    val focus = channels.firstOrNull { it.channelKey == focusKey } ?: channel

    TunedGroupEffects(channel, around, viewModel, onDismiss)
    val status = walkieChannelStatus(channel, around, liveVoiceEnabled, viewModel)
    PlayOnlyTunedChannel(channel, liveVoice)

    val micPermission = rememberPermissionRequester(MicrophonePermission)
    val scope = rememberCoroutineScope()
    val transmitter = rememberWalkieTransmitter(channel, viewModel, scope)
    val transmitState by transmitter.state.collectAsStateWithLifecycle()
    val hold = remember { WalkieHoldState() }
    CloseMicrophoneWhenAway(transmitter)
    KeepWalkieScreenOn()

    val tape = remember { WalkieTape(scope) }
    val river = tape.riverOf(channel.channelKey)
    (transmitState as? WalkieTransmitState.OnAir)?.let { tape.startTake(it.startedAtMs) }
    val currentTake = tape.currentTake
    WalkieOutcomeFeedback(transmitter, hold, tape, haptics)
    WalkieHoldClock(transmitState, hold, haptics)

    val isTransmitting = transmitState != WalkieTransmitState.Idle
    val keyMode = hold.keyMode(transmitState)
    val accent = keyAccent(keyMode, hold, channel, deck)
    WalkieArrivalHaptics(channel.channelKey, status, isTransmitting, haptics)

    val styleOf = rememberTapeStyles(tape, hold, currentTake.takeIf { isTransmitting }, status.talker, deck.ghost)
    RecordTape(tape, river, transmitter, transmitState, currentTake, status.talker, liveVoice)
    val nowColor = animateNowColor(keyMode, isTransmitting, status.talker, deck)
    val emptyRange = animateEmptyRange(status.alone, isTransmitting, hold, tape, river, accessPrompts)

    val line = walkieStatusLine(keyMode, transmitState, hold, status, accent)
    val readouts = hold.readouts(isTransmitting)

    Column(modifier = Modifier.fillMaxSize()) {
        WalkieTopBar(onDismiss)
        NearbyOffCard(accessPrompts, Modifier.padding(horizontal = PaperSpacing.Screen, vertical = 8.dp))
        WalkieRail(
            channels = channels,
            selectedIndex = selectedIndex,
            target = target,
            focus = focus,
            around = around,
            status = status,
            viewModel = viewModel,
            enabled = !isTransmitting,
            haptics = haptics,
            colors = deck,
            onSelect = { index ->
                channels.getOrNull(index)?.let {
                    target = it
                    hold.outcome = null
                }
            },
            onFocus = { index -> channels.getOrNull(index)?.let { focusKey = it.channelKey } }
        )

        Spacer(Modifier.height(12.dp))
        WalkieDisplay(
            line = line,
            tape = tape,
            river = river,
            styleOf = styleOf,
            nowColor = nowColor,
            emptyRange = emptyRange,
            colors = deck,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = PaperSpacing.Screen)
        )

        Spacer(Modifier.height(12.dp))
        WalkieHoldKey(
            hold = hold,
            transmitter = transmitter,
            isOnAir = { transmitState is WalkieTransmitState.OnAir },
            tape = tape,
            micPermission = micPermission,
            mode = keyMode,
            accent = accent,
            readouts = readouts,
            haptics = haptics,
            colors = deck,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Spacer(Modifier.height(16.dp))
    }
}

/** What the talk key fills with, which the lamp beside the status line repeats. */
@Composable
private fun keyAccent(mode: KeyMode, hold: WalkieHoldState, channel: WalkieTarget, colors: WalkieDeckColors): Color {
    val palette = LocalPaperPalette.current
    val nearLimit = mode == KeyMode.ON_AIR && hold.pastWarning
    return when {
        mode == KeyMode.CANCEL_ARMED -> MaterialTheme.colorScheme.error
        // In Paper the key records in red, like the message field; in Matrix it is the channel.
        colors.isFlat -> palette.accentRed
        nearLimit -> palette.accentOrange
        else -> channel.railColor(palette)
    }
}

@Composable
private fun WalkieTopBar(onDismiss: () -> Unit) {
    BitchatSheetTopBar(
        onClose = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                PaperRowIcon(iconRes = R.drawable.ic_spec_walkie_talkie, tint = LocalPaperPalette.current.action)
                BitchatSheetTitle(text = stringResource(R.string.walkie_title))
            }
        }
    )
}
