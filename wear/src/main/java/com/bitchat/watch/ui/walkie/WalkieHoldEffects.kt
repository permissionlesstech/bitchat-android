package com.bitchat.watch.ui.walkie

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bitchat.android.features.walkie.WalkieOutcome
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTransmitState
import com.bitchat.android.features.walkie.WalkieTransmitter
import com.bitchat.watch.ui.WearHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The microphone never outlives the page, the screen, or the app being in front. */
@Composable
internal fun CloseMicrophoneWhenAway(transmitter: WalkieTransmitter, active: Boolean) {
    DisposableEffect(transmitter) { onDispose { transmitter.release(cancel = true) } }
    LaunchedEffect(active) { if (!active) transmitter.release(cancel = true) }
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

/** Outcome feedback: a buzz now, a ripple or a shake on the pad, and a short-lived status. */
@Composable
internal fun WalkieOutcomeFeedback(transmitter: WalkieTransmitter, hold: WalkieHoldState) {
    val context = LocalContext.current
    LaunchedEffect(transmitter) {
        transmitter.outcomes.collectLatest { result ->
            hold.outcome = result
            when (result) {
                WalkieOutcome.SENT, WalkieOutcome.SENT_AT_LIMIT -> {
                    WearHaptics.click(context)
                    launch {
                        hold.sentPulse.snapTo(0f)
                        hold.sentPulse.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
                    }
                }
                WalkieOutcome.CANCELED -> WearHaptics.reject(context)
                WalkieOutcome.TOO_SHORT, WalkieOutcome.FAILED -> {
                    WearHaptics.reject(context)
                    launch {
                        hold.shake.snapTo(0f)
                        hold.shake.animateTo(
                            0f,
                            keyframes {
                                durationMillis = 360
                                -8f at 50
                                7f at 110
                                -5f at 180
                                3f at 250
                                -1f at 310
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
internal fun WalkieHoldClock(transmitState: WalkieTransmitState, hold: WalkieHoldState) {
    val context = LocalContext.current
    val onAir = transmitState as? WalkieTransmitState.OnAir
    LaunchedEffect(onAir?.startedAtMs) {
        if (onAir == null) return@LaunchedEffect
        WearHaptics.knock(context)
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
