package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.walkie.WalkieTransmitState
import com.bitchat.android.features.walkie.WalkieTransmitter
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState
import java.util.Locale

/** Keeps the colours of the voices on [tape] current, and returns how each of them looks. */
@Composable
internal fun rememberTapeStyles(
    tape: WalkieTape,
    hold: WalkieHoldState,
    ownTake: String?,
    talker: WalkieTalker?,
    ghostColor: Color
): (String) -> RiverVoiceStyle? {
    val errorColor = MaterialTheme.colorScheme.error
    val ownColor = LocalPaperPalette.current.accentOrange
    val youLabel = stringResource(R.string.walkie_you)
    SideEffect {
        if (ownTake != null) {
            // Your take turns red while letting go would throw it away.
            tape.setStyle(ownTake, RiverVoiceStyle(if (hold.cancelArmed) errorColor else ownColor, youLabel))
        }
        if (talker != null) {
            tape.setStyle(talker.tapeVoice, RiverVoiceStyle(talker.color, talker.label))
        }
    }
    return remember(ghostColor, youLabel) {
        { voice -> tape.styleOf(voice, ghostColor, youLabel) }
    }
}

/** Records the tuned channel's [river]: your take while you speak, and whoever is talking. */
@Composable
internal fun RecordTape(
    tape: WalkieTape,
    river: WalkieRiverBuffer,
    transmitter: WalkieTransmitter,
    transmitState: WalkieTransmitState,
    currentTake: String?,
    talker: WalkieTalker?,
    liveVoice: LiveVoiceManager
) {
    val latestTalkerVoice by rememberUpdatedState(talker?.tapeVoice)
    val latestTake by rememberUpdatedState(currentTake)
    val latestSpeaking by rememberUpdatedState(
        transmitState is WalkieTransmitState.OnAir || transmitState is WalkieTransmitState.Sending
    )
    val latestTransmitter by rememberUpdatedState(transmitter)
    val riverActive = transmitState != WalkieTransmitState.Idle || talker != null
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
}

/** The colour of the tape's "now" light: whoever is on air. */
@Composable
internal fun animateNowColor(
    mode: KeyMode,
    isTransmitting: Boolean,
    talker: WalkieTalker?,
    colors: WalkieDeckColors
): State<Color> = animatePaperColorAsState(
    targetValue = when {
        mode == KeyMode.CANCEL_ARMED -> MaterialTheme.colorScheme.error
        isTransmitting -> LocalPaperPalette.current.accentOrange
        talker != null -> talker.color
        else -> colors.tickMajor
    },
    animationSpec = tween(240),
    label = "walkieNowColor"
)

private val WalkieTalker.tapeVoice: String get() = "peer:" + peerID.lowercase(Locale.ROOT)
