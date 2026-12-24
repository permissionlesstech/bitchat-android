package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import kotlin.math.abs

/** One station on the tuner rail. */
@Immutable
internal data class TunerStation(
    val key: String,
    val label: String,
    val color: Color,
    /** Someone is talking on it right now. */
    val live: Boolean,
    /** A direct, end-to-end encrypted channel: it carries a lock. */
    val isPrivate: Boolean
)

/** Where each station rests on the rail, and which one a position is nearest to. */
internal object TunerStops {
    /** Centres of chips laid side by side with [gap] between them, the first at 0. */
    fun centers(widths: FloatArray, gap: Float): FloatArray {
        val centers = FloatArray(widths.size)
        for (i in 1 until widths.size) {
            centers[i] = centers[i - 1] + widths[i - 1] / 2f + gap + widths[i] / 2f
        }
        return centers
    }

    /** The stop nearest [offset], or 0 when there are none. */
    fun nearest(offset: Float, stops: FloatArray): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        for (i in stops.indices) {
            val distance = abs(stops[i] - offset)
            if (distance < bestDistance) {
                best = i
                bestDistance = distance
            }
        }
        return best
    }
}

/** How much the tuned chip swells. */
private const val TUNED_SCALE = 1.12f

/**
 * The channel switcher: a rail of glass chips, `#mesh` first and then everyone in range. Flick it
 * and it coasts, then springs onto the nearest chip; tap a chip to tune straight to it. The chip
 * under the centre swells into lit glass in its own colour. Each chip passed clicks under the
 * thumb (livelier where someone is talking), and coming to rest lands with a thud. Someone talking
 * shows dancing bars instead of a dot, private channels carry a lock, and while [searching] empty
 * slots pulse on either side where people will appear. Locked while [enabled] is false, so the
 * target never changes on air.
 */
@Composable
internal fun WalkieTuner(
    stations: List<TunerStation>,
    selectedIndex: Int,
    enabled: Boolean,
    searching: Boolean,
    haptics: WalkieHaptics,
    colors: WalkieDeckColors,
    onSelect: (Int) -> Unit,
    onFocus: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val rail = rememberTunerRail(stations, colors)
    val motion = rememberTunerMotion(stations, selectedIndex, rail.stops, haptics, onSelect, onFocus)
    val decay = rememberSplineBasedDecay<Float>()

    val enabledFraction by animateFloatAsState(
        targetValue = if (enabled) 1f else 0f,
        animationSpec = tween(220),
        label = "walkieTunerEnabled"
    )

    val appear = rememberArrivals(stations)
    val phase = rememberTunerPhase(animated = searching || stations.any { it.live })

    val count = stations.size
    val selected = stations.getOrNull(selectedIndex)
    val a11y = stringResource(R.string.walkie_a11y_channel, selected?.label.orEmpty(), selectedIndex + 1, count)
    val a11yNext = stringResource(R.string.walkie_a11y_next_channel)
    val a11yPrevious = stringResource(R.string.walkie_a11y_previous_channel)

    Canvas(
        modifier = modifier
            .semantics {
                contentDescription = a11y
                if (enabled) {
                    customActions = listOf(
                        CustomAccessibilityAction(a11yPrevious) {
                            motion.step(-1)
                            true
                        },
                        CustomAccessibilityAction(a11yNext) {
                            motion.step(1)
                            true
                        }
                    )
                }
            }
            .draggable(
                state = rememberDraggableState { delta -> motion.drag(delta) },
                orientation = Orientation.Horizontal,
                enabled = enabled && count > 1,
                onDragStarted = { motion.grab() },
                onDragStopped = { velocity -> motion.release(velocity, decay) }
            )
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { position -> motion.tap(fromCenter = position.x - size.width / 2f) }
            }
            .fadeEdges()
    ) {
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        val time = phase?.value ?: 0f
        val reach = 72.dp.toPx()

        if (searching && count > 0) {
            drawGhostSlots(colors, centerX + rail.stops[0] - motion.offset, rail.widths[0], centerY, time)
        }

        stations.forEachIndexed { index, station ->
            val width = rail.widths.getOrNull(index) ?: return@forEachIndexed
            val layout = rail.layouts.getOrNull(index) ?: return@forEachIndexed
            val x = centerX + rail.stops[index] - motion.offset
            if (x + width < 0f || x - width > size.width) return@forEachIndexed
            val tuned = (1f - abs(x - centerX) / reach).coerceIn(0f, 1f)
            val shown = appear[station.key] ?: 1f
            val dim = if (index == selectedIndex) 1f else 0.4f + 0.6f * enabledFraction
            val scale = (1f + (TUNED_SCALE - 1f) * tuned) * (0.8f + 0.2f * shown)
            withTransform({ scale(scale, scale, Offset(x, centerY)) }) {
                drawChip(
                    station = station,
                    layout = layout,
                    left = x - width / 2f,
                    width = width,
                    centerY = centerY,
                    tuned = tuned,
                    alpha = (dim * shown).coerceIn(0f, 1f),
                    time = time,
                    colors = colors
                )
            }
        }
    }
}

/** How far each station has popped in, by key. */
@Composable
private fun rememberArrivals(stations: List<TunerStation>): Map<String, Float> {
    // Newcomers pop in; whoever was already here when the sheet opened does not.
    val opening = remember { booleanArrayOf(true) }
    val appear = HashMap<String, Float>(stations.size)
    stations.forEach { station ->
        key(station.key) {
            val progress = remember { Animatable(if (opening[0]) 1f else 0f) }
            LaunchedEffect(Unit) { progress.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 260f)) }
            appear[station.key] = progress.value
        }
    }
    LaunchedEffect(Unit) { opening[0] = false }
    return appear
}

/** Runs the dancing bars and the pulsing slots; null while nothing on the rail is [animated]. */
@Composable
private fun rememberTunerPhase(animated: Boolean): State<Float>? {
    return if (animated) {
        val transition = rememberInfiniteTransition(label = "walkieTunerPhase")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2_400, easing = LinearEasing), RepeatMode.Restart),
            label = "walkieTunerPhaseValue"
        )
    } else null
}

/** The rail fades out at both edges, like a dial disappearing behind a bezel. */
private fun Modifier.fadeEdges(): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.horizontalGradient(
                0f to Color.Transparent,
                0.14f to Color.Black,
                0.86f to Color.Black,
                1f to Color.Transparent
            ),
            blendMode = BlendMode.DstIn
        )
    }
