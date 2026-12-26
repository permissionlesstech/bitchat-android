package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitchat.android.features.walkie.WalkieOutcome
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTransmitState

/** The current hold on the talk key as the screen shows it, and how the last one ended. */
internal class WalkieHoldState {
    /** Letting go now would throw the take away. */
    var cancelArmed by mutableStateOf(false)

    /** How the last hold ended, for the moment the status line says so. */
    var outcome by mutableStateOf<WalkieOutcome?>(null)

    // Elapsed time drives the time ring every frame, but the readouts change only once a second.
    var elapsedMs by mutableLongStateOf(0L)
    val elapsedSeconds by derivedStateOf { elapsedMs / 1_000L }
    val pastWarning by derivedStateOf { WalkieTalkieRules.isNearLimit(elapsedMs) }

    /** The ripple of a sent note (0 to 1) and the sideways shake of a failed one, in dp. */
    val sentPulse = Animatable(1f)
    val shake = Animatable(0f)

    fun keyMode(transmitState: WalkieTransmitState): KeyMode = when {
        transmitState is WalkieTransmitState.Sending -> KeyMode.SENDING
        transmitState is WalkieTransmitState.OnAir && cancelArmed -> KeyMode.CANCEL_ARMED
        transmitState is WalkieTransmitState.OnAir -> KeyMode.ON_AIR
        else -> KeyMode.IDLE
    }

    /** The time on air, for the left of the key, and the time left, for its right. */
    fun readouts(isTransmitting: Boolean): Pair<KeyReadout, KeyReadout> {
        val elapsedLabel = WalkieTalkieRules.clockLabel(elapsedSeconds * 1_000L)
        val remainingLabel = WalkieTalkieRules.clockLabel(
            (WalkieTalkieRules.MAX_TRANSMISSION_MS - elapsedSeconds * 1_000L).coerceAtLeast(0L)
        )
        val start = KeyReadout(value = if (isTransmitting) elapsedLabel else "", caption = "")
        // The countdown appears only for the last ten seconds, when it matters.
        val end = KeyReadout(value = if (isTransmitting && pastWarning) remainingLabel else "", caption = "")
        return start to end
    }
}
