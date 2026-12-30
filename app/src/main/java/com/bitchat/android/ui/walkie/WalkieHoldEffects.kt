package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bitchat.android.features.walkie.WalkieOutcome
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.features.walkie.WalkieTransmitState
import com.bitchat.android.features.walkie.WalkieTransmitter
import com.bitchat.android.features.walkie.asWalkieRecorder
import com.bitchat.android.features.walkie.channelKey
import com.bitchat.android.ui.chat.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The transmitter of the tuned [channel]: retuning makes a new one. */
@Composable
internal fun rememberWalkieTransmitter(
    channel: WalkieTarget,
    viewModel: ChatViewModel,
    scope: CoroutineScope
): WalkieTransmitter = remember(channel.channelKey) {
    val sendTo = channel.peerIDOrNull
    WalkieTransmitter(
        scope = scope,
        recorderFactory = { viewModel.createVoiceRecorder(sendTo, null).asWalkieRecorder() },
        onSendClip = { clip -> viewModel.sendWalkieVoiceClip(sendTo, null, clip) }
    )
}

/** Never leaves the microphone open behind a closed sheet or a retuned channel. */
@Composable
internal fun CloseMicrophoneWhenAway(transmitter: WalkieTransmitter) {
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
}

/** A radio you are holding should not go dark mid-sentence. */
@Composable
internal fun KeepWalkieScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
}

/**
 * Outcome feedback: a haptic now, a ripple or a shake on the key, and a short-lived status.
 * A hold too short to send leaves no words and no trace on the tape, only the double tick.
 */
@Composable
internal fun WalkieOutcomeFeedback(
    transmitter: WalkieTransmitter,
    hold: WalkieHoldState,
    tape: WalkieTape,
    haptics: WalkieHaptics
) {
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
            delay(WalkieTalkieRules.OUTCOME_VISIBLE_MS)
            hold.outcome = null
        }
    }
}

/** Runs the clock of the current hold, and winds it back once nothing is on air. */
@Composable
internal fun WalkieHoldClock(transmitState: WalkieTransmitState, hold: WalkieHoldState, haptics: WalkieHaptics) {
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
}

/** Lets the hand feel someone starting to talk or coming into range, unless we are on air. */
@Composable
internal fun WalkieArrivalHaptics(
    channelKey: String,
    status: WalkieChannelStatus,
    isTransmitting: Boolean,
    haptics: WalkieHaptics
) {
    val talker = status.talker
    val nearbyCount = status.nearbyCount
    // The squelch opening: someone starts talking on the tuned channel while we listen.
    val latestTransmitting by rememberUpdatedState(isTransmitting)
    LaunchedEffect(talker?.peerID, channelKey) {
        if (talker != null && !latestTransmitting) haptics.perform(WalkieHaptic.INCOMING)
    }
    // And a softer one of the same when someone comes into range.
    val lastNearby = remember { intArrayOf(nearbyCount) }
    LaunchedEffect(nearbyCount) {
        if (nearbyCount > lastNearby[0] && !latestTransmitting) haptics.perform(WalkieHaptic.INCOMING)
        lastNearby[0] = nearbyCount
    }
}
