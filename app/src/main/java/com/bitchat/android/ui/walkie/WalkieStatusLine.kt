package com.bitchat.android.ui.walkie

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.features.walkie.WalkieOutcome
import com.bitchat.android.features.walkie.WalkieReadiness
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTransmitState
import com.bitchat.android.ui.theme.LocalPaperPalette

/** The screen's top line: what is happening now, a lamp in its colour, and a hint on the right. */
@Immutable
internal data class WalkieStatusLine(val headline: Pair<String, Color>?, val lamp: Color?, val end: String)

/** Each thing is said once: the screen says what is happening, the key shows time. */
@Composable
internal fun walkieStatusLine(
    mode: KeyMode,
    transmitState: WalkieTransmitState,
    hold: WalkieHoldState,
    status: WalkieChannelStatus,
    accent: Color
): WalkieStatusLine {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val isLive = WalkieTalkieRules.isStreamingLive(transmitState)
    val readiness = status.readiness
    val talker = status.talker
    val headline: Pair<String, Color>? = when {
        mode == KeyMode.CANCEL_ARMED -> stringResource(R.string.walkie_release_to_cancel) to colorScheme.error
        // The 300 ms tail after release: too short to read, so the screen stays quiet.
        mode == KeyMode.SENDING -> null
        mode == KeyMode.ON_AIR -> stringResource(
            if (isLive || readiness == WalkieReadiness.INTERNET) R.string.walkie_on_air else R.string.walkie_recording
        ) to colorScheme.onSurface
        hold.outcome != null -> outcomeText(hold.outcome!!, palette.accentGreen, colorScheme.error)
        talker != null -> stringResource(R.string.walkie_talking, talker.label) to talker.color
        status.alone -> null
        // Streaming live is the normal case and needs no words; only say so when it will not.
        readiness == WalkieReadiness.VOICE_NOTE ->
            stringResource(R.string.walkie_ready_voice_note) to colorScheme.onSurfaceVariant
        readiness == WalkieReadiness.LIVE_OFF ->
            stringResource(R.string.walkie_ready_live_off) to colorScheme.onSurfaceVariant
        else -> null
    }
    val lamp = when {
        mode == KeyMode.ON_AIR -> accent
        mode == KeyMode.IDLE && hold.outcome == null && talker != null -> talker.color
        else -> null
    }
    val end = when {
        mode == KeyMode.ON_AIR -> stringResource(R.string.walkie_hint_slide_cancel)
        else -> ""
    }
    return WalkieStatusLine(headline, lamp, end)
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
