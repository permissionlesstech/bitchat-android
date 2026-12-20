package com.bitchat.android.ui.walkie

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

/** What the talk key is doing. */
internal enum class KeyMode { IDLE, ON_AIR, CANCEL_ARMED, SENDING }

/** Height of the whole key, well included. Big enough to find without looking. */
internal val WalkieKeyHeight = 184.dp

private val WellRadius = 34.dp
private val WellInset = 9.dp

/** How far the keycap travels when pressed, and how much of its side shows at rest. */
private val KeyTravel = 6.dp
private val CapSide = 8.dp

/** Distance the finger may stray off the key before a release discards the audio. */
private val CancelSlop = 28.dp

/**
 * The talk key: a keycap sitting in a recessed well across the bottom of the screen. It travels
 * down under the thumb, its LED strip and face light up while on air (brighter with the voice),
 * it lifts, tilts and turns red when the finger slides off to cancel, and it springs back with a
 * ripple when a note goes out. The whole key is the touch target.
 */
@Composable
internal fun WalkieKey(
    mode: KeyMode,
    accent: Color,
    level: StateFlow<Float>,
    progress: () -> Float,
    title: String,
    subtitle: String?,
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
        mode == KeyMode.CANCEL_ARMED -> 0.35f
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
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 600f),
        label = "walkieKeyCancel"
    )
    val glowColor by animateColorAsState(accent, tween(BitchatMotion.EMPHASIZED_MS), label = "walkieKeyAccent")

    // The face follows the microphone while on air.
    val meter = remember { Animatable(0f) }
    LaunchedEffect(mode == KeyMode.ON_AIR) {
        if (mode != KeyMode.ON_AIR) {
            meter.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS))
        } else {
            level.collectLatest { target -> meter.animateTo(target, spring(dampingRatio = 0.8f, stiffness = 420f)) }
        }
    }

    // At rest the LED breathes, inviting a press.
    val breath = if (mode == KeyMode.IDLE && !fingerDown) {
        val transition = rememberInfiniteTransition(label = "walkieKeyBreath")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "walkieKeyBreathPhase"
        )
    } else null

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
                progress = if (transmitting) progress() else 0f,
                breath = breath?.value ?: 1f,
                sent = sentPulse(),
                shake = shakeOffset().dp.toPx()
            )
        }

        // The legend rides on the keycap, so it moves, tilts and shakes with it.
        val labelColor = lerp(lerp(colors.label, colors.litLabel, lit), Color(0xFFFFB3AD), cancel)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = WellInset + CapSide + 16.dp, start = 28.dp, end = 28.dp)
                .graphicsLayer {
                    translationY = travel.value * KeyTravel.toPx()
                    translationX = shakeOffset().dp.toPx()
                    rotationZ = -1.6f * cancel
                },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AnimatedContent(
                targetState = title,
                transitionSpec = {
                    (fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                        slideInVertically(tween(BitchatMotion.STANDARD_MS)) { it / 2 }) togetherWith
                        (fadeOut(tween(BitchatMotion.QUICK_MS)) +
                            slideOutVertically(tween(BitchatMotion.QUICK_MS)) { -it / 2 }) using
                        SizeTransform(clip = false)
                },
                label = "walkieKeyTitle"
            ) { text ->
                Text(
                    text = text,
                    fontFamily = BitchatFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    letterSpacing = 0.22.em,
                    color = labelColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            AnimatedContent(
                targetState = subtitle.orEmpty(),
                transitionSpec = { fadeIn(tween(BitchatMotion.STANDARD_MS)) togetherWith fadeOut(tween(BitchatMotion.QUICK_MS)) },
                label = "walkieKeySubtitle"
            ) { text ->
                Text(
                    text = text,
                    fontFamily = BitchatFontFamily,
                    fontSize = 10.sp,
                    color = lerp(colors.labelDim, colors.litLabel.copy(alpha = 0.75f), lit),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp)
                )
            }
        }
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
    breath: Float,
    sent: Float,
    shake: Float
) {
    val wellRadius = CornerRadius(WellRadius.toPx())

    // Sent: a ring leaves the key and fades, like a ripple off a dropped stone.
    if (sent < 1f) {
        val grow = 14.dp.toPx() * sent
        drawRoundRect(
            color = accent.copy(alpha = 0.45f * (1f - sent)),
            topLeft = Offset(-grow, -grow),
            size = Size(size.width + grow * 2f, size.height + grow * 2f),
            cornerRadius = CornerRadius(WellRadius.toPx() + grow),
            style = Stroke(width = 2.dp.toPx())
        )
    }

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
    }
    drawRoundRect(
        brush = Brush.verticalGradient(
            0.75f to Color.Transparent,
            1f to colors.wellHighlight
        ),
        cornerRadius = wellRadius,
        style = Stroke(width = 1.dp.toPx())
    )

    val inset = WellInset.toPx()
    val sideDepth = CapSide.toPx()
    val faceWidth = size.width - inset * 2f
    val faceHeight = size.height - inset * 2f - sideDepth
    val faceTop = inset + travel * KeyTravel.toPx()
    val faceRadius = CornerRadius(WellRadius.toPx() - inset)
    val pivot = Offset(size.width / 2f, faceTop + faceHeight / 2f)

    withTransform({
        translate(left = shake)
        rotate(-1.6f * cancel, pivot)
    }) {
        // Glow spilling into the well around a lit key, swelling with the voice.
        val glow = lit * (0.55f + 0.45f * level) + cancel * 0.6f
        if (glow > 0.01f) {
            for (ring in 1..3) {
                val spread = ring * 4.dp.toPx()
                drawRoundRect(
                    color = accent.copy(alpha = 0.11f * glow / ring),
                    topLeft = Offset(inset - spread, faceTop - spread),
                    size = Size(faceWidth + spread * 2f, faceHeight + sideDepth + spread * 2f),
                    cornerRadius = CornerRadius(faceRadius.x + spread)
                )
            }
        }

        // The keycap's side and its shadow: tall at rest, almost gone when pressed home.
        drawRoundRect(
            color = colors.capShadow,
            topLeft = Offset(inset, inset + sideDepth + 4.dp.toPx()),
            size = Size(faceWidth, faceHeight),
            cornerRadius = faceRadius
        )
        drawRoundRect(
            color = colors.capSide,
            topLeft = Offset(inset, inset + sideDepth),
            size = Size(faceWidth, faceHeight),
            cornerRadius = faceRadius
        )

        // The face: dark resin at rest, lit green on air, red when a release would drop the audio.
        val top = lerp(lerp(colors.faceTop, colors.litTop, lit), colors.cancelTop, cancel)
        val bottom = lerp(lerp(colors.faceBottom, colors.litBottom, lit), colors.cancelBottom, cancel)
        val faceOffset = Offset(inset, faceTop)
        val faceSize = Size(faceWidth, faceHeight)
        drawRoundRect(
            brush = Brush.verticalGradient(listOf(top, bottom), startY = faceTop, endY = faceTop + faceHeight),
            topLeft = faceOffset,
            size = faceSize,
            cornerRadius = faceRadius
        )

        // The 60 s budget fills the face from the left while on air.
        if (progress > 0f && lit > 0f) {
            val facePath = Path().apply {
                addRoundRect(RoundRect(inset, faceTop, inset + faceWidth, faceTop + faceHeight, faceRadius))
            }
            clipPath(facePath) {
                drawRect(
                    color = accent.copy(alpha = 0.22f * lit),
                    topLeft = faceOffset,
                    size = Size(faceWidth * progress, faceHeight)
                )
            }
        }

        // Light catching the top edge, and a thin accent hairline around the cap.
        drawRoundRect(
            brush = Brush.verticalGradient(
                0f to colors.faceHighlight,
                0.2f to Color.Transparent,
                startY = faceTop,
                endY = faceTop + faceHeight
            ),
            topLeft = faceOffset,
            size = faceSize,
            cornerRadius = faceRadius,
            style = Stroke(width = 1.dp.toPx())
        )
        drawRoundRect(
            color = accent.copy(alpha = 0.14f + 0.3f * lit + 0.3f * cancel),
            topLeft = faceOffset,
            size = faceSize,
            cornerRadius = faceRadius,
            style = Stroke(width = 1.dp.toPx())
        )

        drawLed(accent, centerX = size.width / 2f, top = faceTop + 12.dp.toPx(), width = faceWidth * 0.36f,
            intensity = if (lit > 0f || cancel > 0f) maxOf(lit * (0.7f + 0.3f * level), cancel) else 0.3f + 0.35f * breath)

        // Grip ridges in the middle of the cap.
        val gripWidth = faceWidth * 0.52f
        val gripLeft = (size.width - gripWidth) / 2f
        var ridgeY = faceTop + 32.dp.toPx()
        val ridgeEnd = ridgeY + 42.dp.toPx()
        while (ridgeY < ridgeEnd) {
            drawRoundRect(
                color = colors.ridgeDark,
                topLeft = Offset(gripLeft, ridgeY),
                size = Size(gripWidth, 2.dp.toPx()),
                cornerRadius = CornerRadius(1.dp.toPx())
            )
            drawRect(
                color = colors.ridgeLight,
                topLeft = Offset(gripLeft, ridgeY + 2.dp.toPx()),
                size = Size(gripWidth, 1.dp.toPx())
            )
            ridgeY += 6.dp.toPx()
        }
    }
}

/** A short light strip with a soft bloom, like the tally lamp on a radio. */
private fun DrawScope.drawLed(color: Color, centerX: Float, top: Float, width: Float, intensity: Float) {
    val height = 3.dp.toPx()
    fun strip(extra: Dp, alpha: Float) {
        val grow = extra.toPx()
        drawRoundRect(
            color = color.copy(alpha = alpha.coerceIn(0f, 1f)),
            topLeft = Offset(centerX - width / 2f - grow, top - grow),
            size = Size(width + grow * 2f, height + grow * 2f),
            cornerRadius = CornerRadius(height / 2f + grow)
        )
    }
    strip(8.dp, 0.08f * intensity)
    strip(4.dp, 0.18f * intensity)
    strip(0.dp, 0.25f + 0.75f * intensity)
}
