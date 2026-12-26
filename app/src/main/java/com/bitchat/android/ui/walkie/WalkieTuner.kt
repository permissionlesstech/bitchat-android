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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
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
import com.bitchat.android.ui.theme.BitchatMotion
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
    val laidOut = rememberTunerLayout(stations, colors)
    val chips = stations.mapIndexed { i, station -> TunerChip(station, laidOut.layouts[i], laidOut.widths[i]) }
    val rail = rememberTunerRail(chips, laidOut.stops, selectedIndex)
    val motion = rememberTunerMotion(rail, stations, selectedIndex, laidOut.stops, haptics, onSelect, onFocus)
    val decay = rememberSplineBasedDecay<Float>()

    val enabledFraction by animateFloatAsState(
        targetValue = if (enabled) 1f else 0f,
        animationSpec = tween(220),
        label = "walkieTunerEnabled"
    )

    val fades = rememberTunerFades(stations, chips, rail)
    val ghosts = animateFloatAsState(
        targetValue = if (searching) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "walkieTunerGhosts"
    )
    val hasGhosts by remember { derivedStateOf { ghosts.value > 0f } }
    val phase = rememberTunerPhase(animated = searching || hasGhosts || fades.isFading || stations.any { it.live })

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

        if (hasGhosts && count > 0) {
            val first = stations[0].key
            drawGhostSlots(
                colors,
                centerX + rail.centerOf(first) - rail.offset,
                rail.widthOf(first),
                centerY,
                time,
                ghosts.value
            )
        }

        (rail.leaving + chips).forEach { chip ->
            val layout = chip.layout ?: return@forEach
            val width = rail.widthOf(chip.key)
            val x = centerX + rail.centerOf(chip.key) - rail.offset
            if (x + width < 0f || x - width > size.width) return@forEach
            val tuned = (1f - abs(x - centerX) / reach).coerceIn(0f, 1f)
            val shown = fades.presences[chip.key]?.value ?: 1f
            val dim = if (chip.key == selected?.key) 1f else 0.4f + 0.6f * enabledFraction
            val scale = (1f + (TUNED_SCALE - 1f) * tuned) * (0.8f + 0.2f * shown)
            withTransform({ scale(scale, scale, Offset(x, centerY)) }) {
                drawChip(
                    station = chip.station,
                    layout = layout,
                    left = x - width / 2f,
                    width = width,
                    centerY = centerY,
                    tuned = tuned,
                    live = fades.lives[chip.key]?.value ?: 0f,
                    alpha = (dim * shown).coerceIn(0f, 1f),
                    time = time,
                    colors = colors
                )
            }
        }
    }
}

/** How much of each chip is there, and how much it shows of someone talking, by key. Read while drawing. */
private class TunerFades(
    val presences: Map<String, Animatable<Float, *>>,
    val lives: Map<String, State<Float>>,
    /** Still changing back from talking. */
    val isFading: Boolean
)

@Composable
private fun rememberTunerFades(stations: List<TunerStation>, chips: List<TunerChip>, rail: TunerRail): TunerFades {
    // Newcomers pop in and those who leave fade out; whoever was already here when the sheet opened
    // is simply there.
    val opening = remember { booleanArrayOf(true) }
    val presences = remember { HashMap<String, Animatable<Float, *>>() }
    val lives = remember { HashMap<String, State<Float>>() }
    val stationKeys = stations.mapTo(HashSet()) { it.key }
    var isFading = false
    (chips + rail.leaving).forEach { chip ->
        key(chip.key) {
            val isHere = chip.key in stationKeys
            val presence = remember { Animatable(if (opening[0]) 1f else 0f) }
            LaunchedEffect(isHere) {
                if (isHere) {
                    presence.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 260f))
                } else {
                    presence.animateTo(0f, tween(BitchatMotion.QUICK_MS))
                    rail.forget(chip.key)
                }
            }
            presences[chip.key] = presence
            val live = animateFloatAsState(
                targetValue = if (chip.station.live) 1f else 0f,
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                label = "walkieTunerLive"
            )
            lives[chip.key] = live
            val isLit by remember { derivedStateOf { live.value > 0f } }
            isFading = isFading || isLit
        }
    }
    LaunchedEffect(Unit) { opening[0] = false }
    return TunerFades(presences, lives, isFading)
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
