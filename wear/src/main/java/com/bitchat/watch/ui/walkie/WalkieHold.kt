package com.bitchat.watch.ui.walkie

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitchat.android.features.walkie.WalkieOutcome
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTransmitState

/** What the watch's radio is doing, which decides how the whole screen looks. */
internal enum class WalkieMode { IDLE, RECEIVING, ON_AIR, CANCEL_ARMED, SENDING }

/**
 * Cancel can only be armed while the user is actively holding a transmission (opening the mic or
 * on air). Once the hold finishes at the 60 s cap, moves into its release tail, or fails back to
 * idle, dragging the finger away before lifting must not arm cancel or buzz.
 */
internal fun canArmWalkieCancel(state: WalkieTransmitState): Boolean =
    state is WalkieTransmitState.Starting || state is WalkieTransmitState.OnAir

/** The current hold on the pad as the screen shows it, and how the last one ended. */
internal class WalkieHoldState {
    /** Letting go now would throw the take away. */
    var cancelArmed by mutableStateOf(false)

    /** How the last hold ended, for the moment the status lines say so. */
    var outcome by mutableStateOf<WalkieOutcome?>(null)

    // Elapsed time drives the bezel clock every frame, but the words change only once a second.
    var elapsedMs by mutableLongStateOf(0L)
    val elapsedSeconds by derivedStateOf { elapsedMs / 1_000L }
    val pastWarning by derivedStateOf { WalkieTalkieRules.isNearLimit(elapsedMs) }

    /** The ripple of a sent note (0 to 1) and the sideways shake of a failed one, in dp. */
    val sentPulse = Animatable(1f)
    val shake = Animatable(0f)

    fun mode(transmitState: WalkieTransmitState, someoneTalking: Boolean): WalkieMode {
        val isTransmitting = transmitState != WalkieTransmitState.Idle
        return when {
            transmitState is WalkieTransmitState.Sending -> WalkieMode.SENDING
            isTransmitting && cancelArmed -> WalkieMode.CANCEL_ARMED
            isTransmitting -> WalkieMode.ON_AIR
            someoneTalking -> WalkieMode.RECEIVING
            else -> WalkieMode.IDLE
        }
    }
}
