package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.ui.theme.BitchatFontFamily
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** One station on the tuner band. */
@Immutable
internal data class TunerStation(
    val key: String,
    val label: String,
    val color: Color,
    /** Someone is talking on it right now. */
    val live: Boolean
)

/** Distance between neighbouring stations on the band. */
private val StationSpacing = 104.dp

/** Ruler ticks between two stations, counting the station's own major tick. */
private const val TICKS_PER_STATION = 8

/** How far past either end the band stretches before it resists. */
private const val OVERSCROLL_RESISTANCE = 0.32f

/**
 * The channel switcher: a horizontal frequency band under a fixed needle. Flick it and it coasts,
 * then springs onto the nearest station; tap a station to tune straight to it. Each station passed
 * clicks under the thumb (a livelier click where someone is talking), and coming to rest on a new
 * one lands with a thud. Locked while [enabled] is false, so the target never changes on air.
 */
@Composable
internal fun WalkieTuner(
    stations: List<TunerStation>,
    selectedIndex: Int,
    enabled: Boolean,
    haptics: WalkieHaptics,
    colors: WalkieDeckColors,
    needleColor: Color,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val spacing = with(density) { StationSpacing.toPx() }
    val count = stations.size
    val maxOffset = (count - 1).coerceAtLeast(0) * spacing

    var offset by remember { mutableFloatStateOf(selectedIndex * spacing) }
    var interacting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val settleJob = remember { arrayOfNulls<Job>(1) }
    val decay = rememberSplineBasedDecay<Float>()
    val latestStations by rememberUpdatedState(stations)
    val latestSelected by rememberUpdatedState(selectedIndex)
    val latestOnSelect by rememberUpdatedState(onSelect)

    // Follow the selection when it moves for other reasons: people join or leave around it.
    LaunchedEffect(selectedIndex, spacing) {
        if (!interacting) offset = selectedIndex * spacing
    }

    // A click for every station the needle crosses while the band is moving.
    LaunchedEffect(spacing) {
        var last = WalkieTalkieRules.nearestStation(offset, spacing, latestStations.size)
        snapshotFlow { offset }.collect { value ->
            val nearest = WalkieTalkieRules.nearestStation(value, spacing, latestStations.size)
            if (nearest != last) {
                last = nearest
                if (interacting) {
                    val live = latestStations.getOrNull(nearest)?.live == true
                    haptics.perform(if (live) WalkieHaptic.DETENT_LIVE else WalkieHaptic.DETENT)
                }
            }
        }
    }

    fun settle(target: Int, velocity: Float) {
        val stationsNow = latestStations.size
        if (stationsNow == 0) return
        val index = target.coerceIn(0, stationsNow - 1)
        val goal = index * spacing
        settleJob[0]?.cancel()
        interacting = true
        // Commit at once, so the channel line and the key answer before the band comes to rest.
        if (index != latestSelected) latestOnSelect(index)
        settleJob[0] = scope.launch {
            var locked = abs(offset - goal) < 1f
            try {
                animate(
                    initialValue = offset,
                    targetValue = goal,
                    initialVelocity = velocity,
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = 240f)
                ) { value, _ ->
                    offset = value
                    if (!locked && abs(value - goal) < 2f) {
                        locked = true
                        haptics.perform(WalkieHaptic.LOCK)
                    }
                }
            } finally {
                interacting = false
            }
        }
    }

    val dragState = rememberDraggableState { delta ->
        val next = offset - delta
        offset = if (next < 0f || next > maxOffset) offset - delta * OVERSCROLL_RESISTANCE else next
    }

    val enabledFraction by animateFloatAsState(
        targetValue = if (enabled) 1f else 0f,
        animationSpec = tween(220),
        label = "walkieTunerEnabled"
    )
    val anyLive = stations.any { it.live }
    val livePulse = if (anyLive) {
        val pulse = rememberInfiniteTransition(label = "walkieTunerLive")
        pulse.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "walkieTunerLivePulse"
        )
    } else null

    val textMeasurer = rememberTextMeasurer()
    val labelStyle = remember {
        TextStyle(fontFamily = BitchatFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
    val layouts = remember { HashMap<String, TextLayoutResult>() }
    val tertiary = MaterialTheme.colorScheme.onSurfaceVariant

    val selected = stations.getOrNull(selectedIndex)
    val a11y = stringResource(
        R.string.walkie_a11y_channel,
        selected?.label.orEmpty(),
        selectedIndex + 1,
        count
    )
    val a11yNext = stringResource(R.string.walkie_a11y_next_channel)
    val a11yPrevious = stringResource(R.string.walkie_a11y_previous_channel)

    Canvas(
        modifier = modifier
            .semantics {
                contentDescription = a11y
                if (enabled) {
                    customActions = listOf(
                        CustomAccessibilityAction(a11yPrevious) {
                            settle(latestSelected - 1, 0f)
                            true
                        },
                        CustomAccessibilityAction(a11yNext) {
                            settle(latestSelected + 1, 0f)
                            true
                        }
                    )
                }
            }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                enabled = enabled && count > 1,
                onDragStarted = {
                    settleJob[0]?.cancel()
                    interacting = true
                },
                onDragStopped = { velocity ->
                    // Dragging right moves the band right, which tunes to lower stations.
                    val bandVelocity = -velocity
                    val target = decay.calculateTargetValue(offset, bandVelocity)
                    settle(WalkieTalkieRules.nearestStation(target, spacing, latestStations.size), bandVelocity)
                }
            )
            .pointerInput(enabled, spacing) {
                if (!enabled) return@pointerInput
                detectTapGestures { position ->
                    val tapped = offset + (position.x - size.width / 2f)
                    settle(WalkieTalkieRules.nearestStation(tapped, spacing, latestStations.size), 0f)
                }
            }
            // The band fades out at both edges, like a dial disappearing behind a bezel.
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        0f to Color.Transparent,
                        0.16f to Color.Black,
                        0.84f to Color.Black,
                        1f to Color.Transparent
                    ),
                    blendMode = BlendMode.DstIn
                )
            }
    ) {
        val centerX = size.width / 2f
        val labelCenter = 16.dp.toPx()
        val rulerTop = 44.dp.toPx()
        val rulerHeight = 18.dp.toPx()
        val tickSpacing = spacing / TICKS_PER_STATION
        val dim = 0.45f + 0.55f * enabledFraction
        val lastStationTick = (count - 1).coerceAtLeast(0) * TICKS_PER_STATION

        // The ruler runs the full width; past the first and last station it fades, so the band's
        // ends stay visible without the dial ever looking empty.
        val firstTick = Math.floorDiv((offset - centerX).toInt(), tickSpacing.toInt().coerceAtLeast(1)) - 1
        val lastTick = Math.floorDiv((offset + centerX).toInt(), tickSpacing.toInt().coerceAtLeast(1)) + 1
        for (tick in firstTick..lastTick) {
            val x = centerX + tick * tickSpacing - offset
            val inBand = tick in 0..lastStationTick
            val major = inBand && tick % TICKS_PER_STATION == 0
            val near = (1f - abs(x - centerX) / (spacing * 1.4f)).coerceIn(0f, 1f)
            val height = if (major) rulerHeight else 9.dp.toPx()
            val base = if (major) colors.tickMajor else colors.tick
            val outside = if (inBand) 1f else 0.4f
            drawRect(
                color = lerp(base, needleColor, near * 0.35f * enabledFraction).copy(alpha = dim * outside),
                topLeft = Offset(x - 0.5.dp.toPx(), rulerTop + (rulerHeight - height)),
                size = Size(1.dp.toPx(), height)
            )
        }

        // Stations: brighter and larger as they near the needle, glowing dots where someone talks.
        stations.forEachIndexed { index, station ->
            val x = centerX + index * spacing - offset
            if (x < -spacing || x > size.width + spacing) return@forEachIndexed
            val proximity = (1f - abs(x - centerX) / (spacing * 1.1f)).coerceIn(0f, 1f)
            val isSelected = index == selectedIndex
            val alpha = (0.4f + 0.6f * proximity) * if (isSelected) 1f else dim
            val scale = 0.86f + 0.24f * proximity
            val color = lerp(tertiary, station.color, 0.4f + 0.6f * proximity)
            val layout = layouts.getOrPut(station.label) { textMeasurer.measure(station.label, labelStyle) }
            val textWidth = layout.size.width * scale
            val dotGap = if (station.live) 9.dp.toPx() else 0f
            val startX = x - (textWidth + dotGap) / 2f
            val textY = labelCenter - layout.size.height * scale / 2f
            if (station.live) {
                val pulse = livePulse?.value ?: 1f
                val dotCenter = Offset(startX + 2.5.dp.toPx(), labelCenter)
                drawCircle(station.color.copy(alpha = 0.25f * pulse * alpha), radius = 5.dp.toPx(), center = dotCenter)
                drawCircle(station.color.copy(alpha = alpha), radius = 2.5.dp.toPx(), center = dotCenter)
            }
            withTransform({
                translate(startX + dotGap, textY)
                scale(scale, scale, Offset.Zero)
            }) {
                drawText(layout, color = color.copy(alpha = alpha))
            }
        }

        // The needle: a lit hairline with a pointer cap, fixed at the centre.
        val needleTop = 38.dp.toPx()
        val needleBottom = size.height - 4.dp.toPx()
        val needleWidth = 2.dp.toPx()
        drawRoundRect(
            color = needleColor.copy(alpha = 0.18f),
            topLeft = Offset(centerX - 4.dp.toPx(), needleTop),
            size = Size(8.dp.toPx(), needleBottom - needleTop),
            cornerRadius = CornerRadius(4.dp.toPx())
        )
        drawRoundRect(
            color = needleColor,
            topLeft = Offset(centerX - needleWidth / 2f, needleTop),
            size = Size(needleWidth, needleBottom - needleTop),
            cornerRadius = CornerRadius(needleWidth / 2f)
        )
        val cap = Path().apply {
            moveTo(centerX - 5.dp.toPx(), needleTop - 6.dp.toPx())
            lineTo(centerX + 5.dp.toPx(), needleTop - 6.dp.toPx())
            lineTo(centerX, needleTop + 1.dp.toPx())
            close()
        }
        drawPath(cap, needleColor)
    }
}
