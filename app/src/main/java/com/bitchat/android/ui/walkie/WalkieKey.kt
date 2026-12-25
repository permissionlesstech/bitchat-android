package com.bitchat.android.ui.walkie

import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.changedToUp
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
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.PI
import kotlin.math.sin

/** What the talk key is doing. */
internal enum class KeyMode { IDLE, ON_AIR, CANCEL_ARMED, SENDING }

/** A reading beside the key: a figure, a small caption, or both. Empty draws nothing. */
@Immutable
internal data class KeyReadout(val value: String, val caption: String)

/** Height of the whole key, well included. Big enough to find without looking. */
internal val WalkieKeyHeight = 172.dp

private val WellRadius = 34.dp
private val DiscDiameter = 104.dp

/** The hairline time ring around the disc. */
private val RingGap = 11.dp
private val RingThickness = 2.dp

/** How far the glow reaches past the disc at full voice. */
private val GlowReach = 30.dp
private val FlatHaloReach = 22.dp

/** The disc sits a little above centre to leave room for the hint underneath. */
private val DiscLift = 9.dp
private val HintSize = 9.sp

/** How much the disc gives under the thumb: a flat key presses in, it does not sink. */
private const val PRESS_SCALE = 0.05f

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
    val lit by animateFloatAsState(
        targetValue = when (mode) {
            KeyMode.ON_AIR -> 1f
            KeyMode.SENDING -> 0.55f
            else -> 0f
        },
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "walkieKeyLit"
    )
    val cancel by animateFloatAsState(
        targetValue = if (mode == KeyMode.CANCEL_ARMED) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 700f),
        label = "walkieKeyCancel"
    )
    val glowColor by animatePaperColorAsState(accent, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieKeyAccent")

    // The level ring follows the microphone while on air.
    val meter = remember { Animatable(0f) }
    LaunchedEffect(mode == KeyMode.ON_AIR) {
        if (mode != KeyMode.ON_AIR) {
            meter.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS))
        } else {
            level.collectLatest { target -> meter.animateTo(target, spring(dampingRatio = 0.8f, stiffness = 420f)) }
        }
    }

    // At rest the microphone breathes, inviting a press; when cancel is armed the chevrons climb.
    val clock = rememberInfiniteTransition(label = "walkieKeyClock")
    val breath by clock.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "walkieKeyBreath"
    )
    val climb by clock.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "walkieKeyClimb"
    )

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
                val slop = CancelSlop.toPx()
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    first.consume()
                    fingerDown = true
                    latestHaptics.perform(WalkieHaptic.KEY_DOWN)
                    var started = false
                    var armed = false
                    var lifted = false
                    try {
                        started = latestOnPress()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == first.id } ?: break
                            if (!change.pressed) {
                                lifted = change.changedToUp()
                                change.consume()
                                break
                            }
                            // Swallow the whole gesture so the sheet never drags underneath a hold.
                            change.consume()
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
                                latestOnCancel(armed)
                            }
                        }
                    } finally {
                        fingerDown = false
                        // A gesture cancelled or torn down mid-hold drops the audio.
                        if (started) latestOnRelease(armed || !lifted)
                    }
                }
            }
    ) {
        val ring by animateFloatAsState(
            targetValue = if (transmitting) 1f else 0f,
            animationSpec = tween(BitchatMotion.STANDARD_MS),
            label = "walkieKeyRing"
        )
        // What was left of the ring stays while it fades out.
        val lastProgress = remember { floatArrayOf(0f) }
        Canvas(Modifier.fillMaxWidth().height(WalkieKeyHeight)) {
            if (transmitting) lastProgress[0] = progress().coerceIn(0f, 1f)
            drawKey(
                colors = colors,
                accent = glowColor,
                travel = travel.value,
                lit = lit,
                cancel = cancel,
                level = meter.value,
                progress = lastProgress[0],
                ring = ring,
                breath = if (mode == KeyMode.IDLE && !fingerDown) breath else 1f,
                climb = climb,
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

private fun DrawScope.drawKey(
    colors: WalkieDeckColors,
    accent: Color,
    travel: Float,
    lit: Float,
    cancel: Float,
    level: Float,
    progress: Float,
    ring: Float,
    breath: Float,
    climb: Float,
    sent: Float,
    shake: Float
) {
    val wellRadius = CornerRadius(WellRadius.toPx())
    val center = Offset(size.width / 2f, size.height / 2f - DiscLift.toPx())
    val radius = DiscDiameter.toPx() / 2f
    val tint = lerp(accent, colors.cancel, cancel)

    // The panel: flat, with a hairline rim. Nothing about it pretends to be deep.
    drawRoundRect(color = colors.well, cornerRadius = wellRadius)
    val wellPath = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, wellRadius)) }
    clipPath(wellPath) {
        // Sent: a ring leaves the disc and fades, like a ripple off a dropped stone.
        if (sent < 1f) {
            drawCircle(
                color = accent.copy(alpha = 0.5f * (1f - sent)),
                radius = radius + 60.dp.toPx() * sent,
                center = center,
                style = Stroke(width = 2.dp.toPx() * (1f - sent * 0.5f))
            )
        }
    }
    drawRoundRect(color = colors.wellRim, cornerRadius = wellRadius, style = Stroke(width = 1.dp.toPx()))

    translate(left = shake) {
        // Behind the disc, light (or a plain halo in Paper) swells with the voice. It is the level meter.
        val glow = lit * (0.45f + 0.55f * level.coerceIn(0f, 1f)) + cancel * 0.6f
        if (glow > 0.01f && colors.isFlat) {
            drawCircle(
                color = tint.copy(alpha = 0.14f * maxOf(lit, cancel).coerceIn(0f, 1f)),
                radius = radius + RingGap.toPx() + FlatHaloReach.toPx() * level.coerceIn(0f, 1f) * lit,
                center = center
            )
        } else if (glow > 0.01f) {
            val reach = radius + GlowReach.toPx() * (0.55f + 0.45f * level.coerceIn(0f, 1f) * lit + 0.2f * cancel)
            drawCircle(
                brush = Brush.radialGradient(
                    0f to tint.copy(alpha = (if (colors.isDark) 0.5f else 0.35f) * glow),
                    (radius / reach) to tint.copy(alpha = (if (colors.isDark) 0.38f else 0.26f) * glow),
                    1f to Color.Transparent,
                    center = center,
                    radius = reach
                ),
                radius = reach,
                center = center
            )
        }

        // Time ring: always there as a hairline; on air the remaining part lights and drains clockwise.
        val ringRadius = radius + RingGap.toPx()
        val ringTopLeft = Offset(center.x - ringRadius, center.y - ringRadius)
        val ringSize = Size(ringRadius * 2f, ringRadius * 2f)
        drawCircle(
            color = lerp(colors.ring, colors.cancel.copy(alpha = 0.35f), cancel),
            radius = ringRadius,
            center = center,
            style = Stroke(width = RingThickness.toPx())
        )
        val remaining = 360f * (1f - progress) * (1f - cancel)
        if (remaining > 0.5f && ring > 0f) {
            drawArc(
                color = accent.copy(alpha = accent.alpha * ring),
                startAngle = -90f + 360f * progress,
                sweepAngle = remaining,
                useCenter = false,
                topLeft = ringTopLeft,
                size = ringSize,
                style = Stroke(width = RingThickness.toPx() + 0.4.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        // The disc: one flat colour. It gives a little under the thumb and springs back.
        val discRadius = radius * (1f - PRESS_SCALE * travel)
        val fill = lerp(lerp(colors.disc, accent, lit), colors.cancel, cancel)
        drawCircle(color = fill, radius = discRadius, center = center)
        val rimAlpha = (1f - lit).coerceAtLeast(0f) * (1f - cancel)
        if (rimAlpha > 0.01f) {
            drawCircle(
                color = colors.discRim.copy(alpha = colors.discRim.alpha * rimAlpha),
                radius = discRadius - 0.5.dp.toPx(),
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )
        }

        // The glyph: a microphone, which gives way to climbing chevrons when a release would cancel.
        val litInk = colors.glyphLit ?: lerp(accent, Color.Black, 0.8f)
        val ink = lerp(colors.glyph.copy(alpha = if (colors.isFlat) 1f else 0.75f + 0.25f * breath), litInk, lit)
        if (cancel < 0.99f) drawMic(ink.copy(alpha = ink.alpha * (1f - cancel)), center)
        if (cancel > 0.01f) drawChevrons(colors.glyphCancel.copy(alpha = 0.9f * cancel), center, climb)
    }
}

/** A microphone outline in the manner of `PaperIcons.Mic`: a capsule in a cradle on a short stand. */
private fun DrawScope.drawMic(color: Color, center: Offset) {
    val stroke = 2.dp.toPx()
    val capsuleWidth = 10.dp.toPx()
    val capsuleHeight = 17.dp.toPx()
    val top = center.y - 14.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - capsuleWidth / 2f, top),
        size = Size(capsuleWidth, capsuleHeight),
        cornerRadius = CornerRadius(capsuleWidth / 2f),
        style = Stroke(width = stroke)
    )
    val cradle = 8.5.dp.toPx()
    drawArc(
        color = color,
        startAngle = 0f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(center.x - cradle, top + capsuleHeight - cradle * 1.25f),
        size = Size(cradle * 2f, cradle * 2f),
        style = Stroke(width = stroke, cap = StrokeCap.Round)
    )
    val stemTop = top + capsuleHeight + cradle * 0.75f
    val stemBottom = stemTop + 4.dp.toPx()
    drawLine(color, Offset(center.x, stemTop), Offset(center.x, stemBottom), strokeWidth = stroke, cap = StrokeCap.Round)
    drawLine(
        color,
        Offset(center.x - 5.dp.toPx(), stemBottom),
        Offset(center.x + 5.dp.toPx(), stemBottom),
        strokeWidth = stroke,
        cap = StrokeCap.Round
    )
}

/** Two chevrons pointing up, brightening one after the other: the way out is up. */
private fun DrawScope.drawChevrons(color: Color, center: Offset, climb: Float) {
    val halfWidth = 10.dp.toPx()
    val rise = 7.dp.toPx()
    for (index in 0..1) {
        val y = center.y + 8.dp.toPx() - index * 12.dp.toPx()
        val pulse = 0.35f + 0.65f * (0.5f + 0.5f * sin(((climb - index * 0.25f) * 2f * PI).toFloat()))
        val path = Path().apply {
            moveTo(center.x - halfWidth, y)
            lineTo(center.x, y - rise)
            lineTo(center.x + halfWidth, y)
        }
        drawPath(
            path = path,
            color = color.copy(alpha = color.alpha * pulse),
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}
