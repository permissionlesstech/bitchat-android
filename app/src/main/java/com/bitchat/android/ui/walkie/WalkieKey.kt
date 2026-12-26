package com.bitchat.android.ui.walkie

import androidx.compose.ui.platform.LocalDensity
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

/** What the talk key is doing. */
internal enum class KeyMode { IDLE, ON_AIR, CANCEL_ARMED, SENDING }

/** A reading beside the key: a figure, a small caption, or both. Empty draws nothing. */
@Immutable
internal data class KeyReadout(val value: String, val caption: String)

/** Height of the whole key, well included. Big enough to find without looking. */
internal val WalkieKeyHeight = 172.dp

private val HintSize = 9.sp

/** Readouts either side of the key. */
private val ReadoutWidth = 76.dp

/** Distance the finger may stray off the key before a release discards the audio. */
private val CancelSlop = 28.dp

/**
 * The talk key ("halo"): a flat disc in a panel across the bottom of the screen. The whole panel
 * is the touch target. The disc gives slightly under the thumb and fills with the channel's colour
 * while on air; a soft glow behind it breathes with your voice, a hairline ring around it drains
 * as the minute runs out, and readouts either side show the time on air and, near the end, the time left.
 * Sliding up off the key turns the disc red with chevrons pointing the way out; letting go there
 * discards the take. A sent note leaves a ripple.
 */
@Composable
internal fun WalkieKey(
    mode: KeyMode,
    accent: Color,
    level: StateFlow<Float>,
    progress: () -> Float,
    start: KeyReadout,
    end: KeyReadout,
    hint: String,
    sentPulse: () -> Float,
    shakeOffset: () -> Float,
    colors: WalkieDeckColors,
    haptics: WalkieHaptics,
    a11yLabel: String,
    a11yOnAir: String,
    a11yTalk: String,
    a11ySend: String,
    onPress: () -> Boolean,
    onCancelArmedChange: (Boolean) -> Unit,
    onRelease: (cancel: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var fingerDown by remember { mutableStateOf(false) }
    val transmitting = mode != KeyMode.IDLE
    val motion = rememberKeyMotion(mode, fingerDown, accent, level)

    val latestOnPress by rememberUpdatedState(onPress)
    val latestOnCancel by rememberUpdatedState(onCancelArmedChange)
    val latestOnRelease by rememberUpdatedState(onRelease)
    val latestHaptics by rememberUpdatedState(haptics)
    val latestTransmitting by rememberUpdatedState(transmitting)

    // The label under the key grows with the text size; the key stays clear of it.
    val hintGrowth = with(LocalDensity.current) { (HintSize.toDp() - HintSize.value.dp) * 1.4f }.coerceAtLeast(0.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(WalkieKeyHeight + hintGrowth)
            .semantics {
                role = Role.Button
                contentDescription = a11yLabel
                if (transmitting) stateDescription = a11yOnAir
                // Screen readers cannot hold: a double-tap starts, the next one sends.
                onClick(label = if (transmitting) a11ySend else a11yTalk) {
                    if (latestTransmitting) latestOnRelease(false) else latestOnPress()
                    true
                }
            }
            .pointerInput(Unit) {
                detectHolds(
                    onFingerDown = {
                        fingerDown = true
                        latestHaptics.perform(WalkieHaptic.KEY_DOWN)
                    },
                    onFingerUp = { fingerDown = false },
                    onPress = { latestOnPress() },
                    onCancelArmedChange = { armed -> latestOnCancel(armed) },
                    onRelease = { cancel -> latestOnRelease(cancel) }
                )
            }
    ) {
        // What was left of the ring stays while it fades out.
        val lastProgress = remember { floatArrayOf(0f) }
        Canvas(Modifier.fillMaxWidth().height(WalkieKeyHeight)) {
            if (transmitting) lastProgress[0] = progress().coerceIn(0f, 1f)
            drawKey(
                colors = colors,
                accent = motion.accent.value,
                travel = motion.travel.value,
                lit = motion.lit.value,
                cancel = motion.cancel.value,
                level = motion.level.value,
                progress = lastProgress[0],
                ring = motion.ring.value,
                breath = if (mode == KeyMode.IDLE && !fingerDown) motion.breath.value else 1f,
                climb = motion.climb.value,
                sent = sentPulse(),
                shake = shakeOffset().dp.toPx()
            )
        }

        val danger = MaterialTheme.colorScheme.error
        val valueColor by animatePaperColorAsState(
            targetValue = when {
                mode == KeyMode.CANCEL_ARMED -> danger
                transmitting -> MaterialTheme.colorScheme.onSurface
                else -> colors.chipText
            },
            animationSpec = tween(BitchatMotion.STANDARD_MS),
            label = "walkieKeyReadout"
        )
        val readoutOffset = Modifier.padding(bottom = DiscLift * 2 + hintGrowth)
        Readout(start, valueColor, colors, Modifier.align(Alignment.CenterStart).then(readoutOffset).padding(start = 10.dp))
        Readout(end, valueColor, colors, Modifier.align(Alignment.CenterEnd).then(readoutOffset).padding(end = 10.dp))
        val hintAlpha by animateFloatAsState(
            targetValue = if (transmitting) 0f else 1f,
            animationSpec = tween(BitchatMotion.STANDARD_MS),
            label = "walkieKeyHint"
        )
        Text(
            text = hint,
            fontFamily = BitchatFontFamily,
            fontSize = HintSize,
            letterSpacing = 0.14.em,
            color = colors.labelDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp)
                .graphicsLayer { alpha = hintAlpha }
                .clearAndSetSemantics { }
        )
    }
}

/** Everything about the key that moves, read only while drawing. */
@Stable
private data class KeyMotion(
    val travel: State<Float>,
    val lit: State<Float>,
    val cancel: State<Float>,
    val accent: State<Color>,
    val level: State<Float>,
    val ring: State<Float>,
    val breath: State<Float>,
    val climb: State<Float>
)

@Composable
private fun rememberKeyMotion(
    mode: KeyMode,
    fingerDown: Boolean,
    accent: Color,
    level: StateFlow<Float>
): KeyMotion {
    val down = when {
        mode == KeyMode.CANCEL_ARMED -> 0.25f
        fingerDown || mode == KeyMode.ON_AIR || mode == KeyMode.SENDING -> 1f
        else -> 0f
    }

    // Down is a fast, dead-beat drop; up is a springy pop past rest and back.
    val travel = remember { Animatable(0f) }
    LaunchedEffect(down) {
        val spec = if (down > travel.value) {
            spring<Float>(dampingRatio = 1f, stiffness = 2_400f)
        } else {
            spring(dampingRatio = 0.38f, stiffness = 520f)
        }
        travel.animateTo(down, spec)
    }
    val lit = animateFloatAsState(
        targetValue = when (mode) {
            KeyMode.ON_AIR -> 1f
            KeyMode.SENDING -> 0.55f
            else -> 0f
        },
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "walkieKeyLit"
    )
    val cancel = animateFloatAsState(
        targetValue = if (mode == KeyMode.CANCEL_ARMED) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 700f),
        label = "walkieKeyCancel"
    )
    val glowColor = animatePaperColorAsState(accent, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieKeyAccent")

    // The level ring follows the microphone while on air.
    val meter = remember { Animatable(0f) }
    LaunchedEffect(mode == KeyMode.ON_AIR) {
        if (mode != KeyMode.ON_AIR) {
            meter.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS))
        } else {
            level.collectLatest { target -> meter.animateTo(target, spring(dampingRatio = 0.8f, stiffness = 420f)) }
        }
    }

    val ring = animateFloatAsState(
        targetValue = if (mode != KeyMode.IDLE) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "walkieKeyRing"
    )

    // At rest the microphone breathes, inviting a press; when cancel is armed the chevrons climb.
    val clock = rememberInfiniteTransition(label = "walkieKeyClock")
    val breath = clock.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "walkieKeyBreath"
    )
    val climb = clock.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "walkieKeyClimb"
    )
    return KeyMotion(travel.asState(), lit, cancel, glowColor, meter.asState(), ring, breath, climb)
}

/** Follows one hold after another; [onRelease] ends every hold whose [onPress] returned true. */
private suspend fun PointerInputScope.detectHolds(
    onFingerDown: () -> Unit,
    onFingerUp: () -> Unit,
    onPress: () -> Boolean,
    onCancelArmedChange: (Boolean) -> Unit,
    onRelease: (cancel: Boolean) -> Unit
) {
    val slop = CancelSlop.toPx()
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        first.consume()
        onFingerDown()
        var started = false
        var armed = false
        var lifted = false
        try {
            started = onPress()
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == first.id } ?: break
                // Swallow the whole gesture so the sheet never drags underneath a hold.
                change.consume()
                if (!change.pressed) break
                if (!started) continue
                val nowArmed = WalkieTalkieRules.isCancelGestureOffKey(
                    change.position.x,
                    change.position.y,
                    size.width.toFloat(),
                    size.height.toFloat(),
                    slop
                )
                if (nowArmed != armed) {
                    armed = nowArmed
                    onCancelArmedChange(armed)
                }
            }
            lifted = true
        } finally {
            onFingerUp()
            // A gesture torn down mid-hold (the key leaving the screen) drops the audio.
            if (started) onRelease(armed || !lifted)
        }
    }
}

@Composable
private fun Readout(readout: KeyReadout, valueColor: Color, colors: WalkieDeckColors, modifier: Modifier) {
    Column(
        modifier = modifier
            .width(ReadoutWidth)
            .clearAndSetSemantics { },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PaperReveal(readout.value.takeIf { it.isNotEmpty() }, style = PaperRevealStyle.Overlay) { value ->
            Text(
                text = value,
                fontFamily = BitchatFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                color = valueColor,
                maxLines = 1
            )
        }
        if (readout.caption.isNotEmpty()) Text(
            text = readout.caption,
            fontFamily = BitchatFontFamily,
            fontSize = 9.sp,
            letterSpacing = 0.14.em,
            lineHeight = 12.sp,
            color = colors.labelDim,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}
