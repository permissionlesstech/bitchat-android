package com.bitchat.android.ui.walkie

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.fillMaxSize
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
import kotlin.math.PI
import kotlin.math.sin

/** What the talk key is doing. */
internal enum class KeyMode { IDLE, ON_AIR, CANCEL_ARMED, SENDING }

/** A reading beside the puck: a figure over a small caption. */
@Immutable
internal data class KeyReadout(val value: String, val caption: String)

/** Height of the whole key, well included. Big enough to find without looking. */
internal val WalkieKeyHeight = 172.dp

private val WellRadius = 34.dp
private val PuckDiameter = 104.dp

/** How far the puck sinks when pressed, and how much of its side shows at rest. */
private val PuckTravel = 4.dp
private val PuckSide = 6.dp

/** The level ring around the puck, and the thin time ring around that. */
private val MeterGap = 9.dp
private val MeterThickness = 7.dp
private val BudgetGap = 5.dp
private val BudgetThickness = 2.dp

/** Readouts either side of the puck. */
private val ReadoutWidth = 76.dp

/** Distance the finger may stray off the key before a release discards the audio. */
private val CancelSlop = 28.dp

private const val METER_SEGMENTS = 36

/** The rings open at the bottom like a gauge: from lower left, clockwise over the top. */
private const val ARC_START = 120f
private const val ARC_SWEEP = 300f

/** The top of the level ring runs hot, warning about clipping. */
private const val HOT_FRACTION = 0.84f

/**
 * The talk key: a round transmit puck in a recessed well across the bottom of the screen, like
 * the PTT button on a handheld radio. The whole well is the touch target. The puck sinks under
 * the thumb and lights in the channel's colour while on air; a segmented ring around it is the
 * level meter, a thin outer ring drains as the minute runs out, and readouts either side show the
 * time on air and the time left. Sliding up off the key turns the puck red with chevrons pointing
 * the way out; letting go there discards the take. A sent note leaves a ripple.
 */
@Composable
internal fun WalkieKey(
    mode: KeyMode,
    accent: Color,
    level: StateFlow<Float>,
    progress: () -> Float,
    start: KeyReadout,
    end: KeyReadout,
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
    val glowColor by animateColorAsState(accent, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieKeyAccent")

    // The level ring follows the microphone while on air.
    val meter = remember { Animatable(0f) }
    LaunchedEffect(mode == KeyMode.ON_AIR) {
        if (mode != KeyMode.ON_AIR) {
            meter.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS))
        } else {
            level.collectLatest { target -> meter.animateTo(target, spring(dampingRatio = 0.8f, stiffness = 420f)) }
        }
    }

    // At rest the puck breathes, inviting a press; when cancel is armed the chevrons climb.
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

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(WalkieKeyHeight)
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
                                latestOnCancel(armed)
                            }
                        }
                        lifted = true
                    } finally {
                        fingerDown = false
                        // A gesture torn down mid-hold (the key leaving the screen) drops the audio.
                        if (started) latestOnRelease(armed || !lifted)
                    }
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawKey(
                colors = colors,
                accent = glowColor,
                travel = travel.value,
                lit = lit,
                cancel = cancel,
                level = meter.value,
                progress = if (transmitting) progress().coerceIn(0f, 1f) else 0f,
                ringsOn = if (transmitting) 1f else 0f,
                breath = if (mode == KeyMode.IDLE && !fingerDown) breath else 1f,
                climb = climb,
                sent = sentPulse(),
                shake = shakeOffset().dp.toPx()
            )
        }

        val danger = MaterialTheme.colorScheme.error
        val valueColor by animateColorAsState(
            targetValue = when {
                mode == KeyMode.CANCEL_ARMED -> danger
                transmitting -> MaterialTheme.colorScheme.onSurface
                else -> colors.chipText
            },
            animationSpec = tween(BitchatMotion.STANDARD_MS),
            label = "walkieKeyReadout"
        )
        Readout(start, valueColor, colors, Modifier.align(Alignment.CenterStart).padding(start = 10.dp))
        Readout(end, valueColor, colors, Modifier.align(Alignment.CenterEnd).padding(end = 10.dp))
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
        if (readout.value.isNotEmpty()) {
            Text(
                text = readout.value,
                fontFamily = BitchatFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                color = valueColor,
                maxLines = 1
            )
        }
        Text(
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
    ringsOn: Float,
    breath: Float,
    climb: Float,
    sent: Float,
    shake: Float
) {
    val wellRadius = CornerRadius(WellRadius.toPx())
    val center = Offset(size.width / 2f, size.height / 2f)
    val radius = PuckDiameter.toPx() / 2f
    val danger = lerp(colors.cancelTop, colors.cancelBottom, 0.3f)
    val ringColor = lerp(accent, danger, cancel)

    // The well, lit from above: dark at the top lip, a faint highlight on the bottom edge.
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(colors.wellTop, colors.wellBottom)),
        cornerRadius = wellRadius
    )
    val wellPath = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, wellRadius)) }
    clipPath(wellPath) {
        drawRect(
            brush = Brush.verticalGradient(
                0f to colors.wellShadow,
                1f to Color.Transparent,
                startY = 0f,
                endY = 16.dp.toPx()
            ),
            size = Size(size.width, 16.dp.toPx())
        )
        // Sent: a ring leaves the puck and fades, like a ripple off a dropped stone.
        if (sent < 1f) {
            drawCircle(
                color = accent.copy(alpha = 0.5f * (1f - sent)),
                radius = radius + 60.dp.toPx() * sent,
                center = center,
                style = Stroke(width = 2.dp.toPx() * (1f - sent * 0.5f))
            )
        }
    }
    drawRoundRect(
        brush = Brush.verticalGradient(0.75f to Color.Transparent, 1f to colors.wellHighlight),
        cornerRadius = wellRadius,
        style = Stroke(width = 1.dp.toPx())
    )

    translate(left = shake) {
        // Level ring: segments light from lower left round the top as the voice gets louder.
        val meterRadius = radius + MeterGap.toPx() + MeterThickness.toPx() / 2f
        val segmentSweep = ARC_SWEEP / METER_SEGMENTS
        val litSegments = level.coerceIn(0f, 1f) * METER_SEGMENTS * lit
        val meterTopLeft = Offset(center.x - meterRadius, center.y - meterRadius)
        val meterSize = Size(meterRadius * 2f, meterRadius * 2f)
        for (segment in 0 until METER_SEGMENTS) {
            val angle = ARC_START + segment * segmentSweep
            val on = (litSegments - segment).coerceIn(0f, 1f)
            val hot = segment >= METER_SEGMENTS * HOT_FRACTION
            val litColor = if (hot && cancel < 0.5f) colors.hot else ringColor
            val restAlpha = if (colors.isDark) 0.7f else 0.9f
            val base = colors.tick.copy(alpha = restAlpha * (0.75f + 0.25f * breath))
            val color = lerp(base, litColor, on)
            if (on > 0.05f && colors.isDark) {
                drawArc(
                    color = litColor.copy(alpha = 0.22f * on),
                    startAngle = angle,
                    sweepAngle = segmentSweep * 0.62f,
                    useCenter = false,
                    topLeft = meterTopLeft,
                    size = meterSize,
                    style = Stroke(width = MeterThickness.toPx() + 5.dp.toPx())
                )
            }
            drawArc(
                color = if (cancel > 0f && on <= 0.05f) lerp(color, danger.copy(alpha = 0.45f), cancel) else color,
                startAngle = angle,
                sweepAngle = segmentSweep * 0.62f,
                useCenter = false,
                topLeft = meterTopLeft,
                size = meterSize,
                style = Stroke(width = MeterThickness.toPx())
            )
        }

        // Time ring: drains clockwise from where the minute started as the budget is spent.
        if (ringsOn > 0f) {
            val budgetRadius = meterRadius + MeterThickness.toPx() / 2f + BudgetGap.toPx() + BudgetThickness.toPx() / 2f
            val budgetTopLeft = Offset(center.x - budgetRadius, center.y - budgetRadius)
            val budgetSize = Size(budgetRadius * 2f, budgetRadius * 2f)
            drawArc(
                color = colors.tick.copy(alpha = 0.6f),
                startAngle = ARC_START,
                sweepAngle = ARC_SWEEP,
                useCenter = false,
                topLeft = budgetTopLeft,
                size = budgetSize,
                style = Stroke(width = BudgetThickness.toPx(), cap = StrokeCap.Round)
            )
            val remaining = ARC_SWEEP * (1f - progress)
            if (remaining > 0.5f) {
                drawArc(
                    color = ringColor,
                    startAngle = ARC_START + ARC_SWEEP * progress,
                    sweepAngle = remaining,
                    useCenter = false,
                    topLeft = budgetTopLeft,
                    size = budgetSize,
                    style = Stroke(width = BudgetThickness.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        // The puck: its shadow and side stay put; the face sinks into them when pressed.
        val base = Offset(center.x, center.y + PuckSide.toPx() / 2f)
        val face = Offset(center.x, base.y - PuckSide.toPx() + travel * PuckTravel.toPx())
        val glow = lit * (0.55f + 0.45f * level) + cancel * 0.8f
        if (glow > 0.01f) {
            drawCircle(
                brush = Brush.radialGradient(
                    0f to ringColor.copy(alpha = 0.42f * glow),
                    1f to Color.Transparent,
                    center = face,
                    radius = radius * 1.55f
                ),
                radius = radius * 1.55f,
                center = face
            )
        }
        drawCircle(colors.capShadow, radius = radius, center = Offset(base.x, base.y + 3.dp.toPx()))
        drawCircle(colors.capSide, radius = radius, center = base)

        val litTop = lerp(accent, Color.White, 0.14f)
        val litBottom = lerp(accent, Color.Black, 0.5f)
        val top = lerp(lerp(colors.faceTop, litTop, lit), colors.cancelTop, cancel)
        val bottom = lerp(lerp(colors.faceBottom, litBottom, lit), colors.cancelBottom, cancel)
        drawCircle(
            brush = Brush.radialGradient(
                0f to top,
                1f to bottom,
                center = Offset(face.x - radius * 0.3f, face.y - radius * 0.45f),
                radius = radius * 1.7f
            ),
            radius = radius,
            center = face
        )
        // Light catching the upper rim, and a fine bevel just inside it.
        drawCircle(
            brush = Brush.verticalGradient(
                0f to colors.faceHighlight,
                0.45f to Color.Transparent,
                startY = face.y - radius,
                endY = face.y + radius
            ),
            radius = radius - 0.5.dp.toPx(),
            center = face,
            style = Stroke(width = 1.dp.toPx())
        )
        drawCircle(
            color = Color.Black.copy(alpha = if (colors.isDark) 0.22f else 0.06f),
            radius = radius - 4.dp.toPx(),
            center = face,
            style = Stroke(width = 1.dp.toPx())
        )

        // The glyph: a microphone, which gives way to climbing chevrons when a release would cancel.
        val litInk = lerp(accent, Color.Black, 0.78f)
        val ink = lerp(colors.glyph.copy(alpha = 0.7f + 0.3f * breath), litInk, lit)
        if (cancel < 0.99f) drawMic(ink.copy(alpha = ink.alpha * (1f - cancel)), face)
        if (cancel > 0.01f) drawChevrons(Color(0xFF2A0503).copy(alpha = 0.85f * cancel), face, climb)
    }
}

/** A microphone: a capsule in a cradle on a short stand. */
private fun DrawScope.drawMic(color: Color, center: Offset) {
    val stroke = 2.2.dp.toPx()
    val capsuleWidth = 10.dp.toPx()
    val capsuleHeight = 17.dp.toPx()
    val top = center.y - 14.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(center.x - capsuleWidth / 2f, top),
        size = Size(capsuleWidth, capsuleHeight),
        cornerRadius = CornerRadius(capsuleWidth / 2f)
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
