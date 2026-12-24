package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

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
}
