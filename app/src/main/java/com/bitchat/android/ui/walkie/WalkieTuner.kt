package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.calculateTargetValue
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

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

/** A chip as laid out: its station, its name and how wide both make it. */
@Immutable
internal class TunerChip(val station: TunerStation, val layout: TextLayoutResult?, val width: Float) {
    val key: String get() = station.key
}

/**
 * The rail under the centre, and where its chips are drawn while it rearranges itself. Stops change
 * at once, so that tuning is always exact; what is drawn catches up as [arrival] goes to 1. The rail
 * moves along with the chip under the centre, so that people coming and going around it do not push
 * it away.
 */
internal class TunerRail(start: Float = 0f) {
    private class Place(var chip: TunerChip, var center: Float) {
        /** How far the chip still was from its stop and its width when the rail last changed. */
        var centerAhead = 0f
        var widthAhead = 0f
    }

    private val places = LinkedHashMap<String, Place>()

    /** What drags and glides move; it does not notice when the rail changes under it. */
    var travel by mutableFloatStateOf(start)

    /** How far changes of the rail have moved it since. */
    var base by mutableFloatStateOf(0f)
        private set

    /** The position on the rail that is under the centre. */
    val offset: Float get() = travel + base

    var arrival by mutableFloatStateOf(1f)

    /** Counts the times the rail rearranged itself. */
    var version = 0
        private set

    /** Chips on their way out. They stay where they were until [forget]. */
    var leaving by mutableStateOf(emptyList<TunerChip>())
        private set

    fun update(chips: List<TunerChip>, stops: FloatArray) {
        val present = places.filterKeys { key -> leaving.none { it.key == key } }
        val isSame = present.size == chips.size && chips.withIndex().all { (i, chip) ->
            present[chip.key]?.let { it.center == stops[i] && it.chip.width == chip.width } == true
        }
        if (isSame) {
            chips.forEach { places.getValue(it.key).chip = it }
            return
        }
        val next = chips.withIndex().associate { (i, chip) -> chip.key to stops[i] }
        val shift = present.filterKeys { it in next }.minByOrNull { (key, _) -> abs(centerOf(key) - offset) }
            ?.let { (key, place) -> next.getValue(key) - place.center } ?: 0f
        val isFirst = places.isEmpty()
        places.forEach { (key, place) ->
            val center = centerOf(key) + shift
            val width = widthOf(key)
            place.center = next[key] ?: center
            place.centerAhead = center - place.center
            place.widthAhead = width - (chips.firstOrNull { it.key == key }?.width ?: width)
        }
        chips.forEachIndexed { i, chip -> places.getOrPut(chip.key) { Place(chip, stops[i]) }.chip = chip }
        leaving = places.values.filter { it.chip.key !in next }.map { it.chip }
        base += shift
        if (!isFirst) {
            arrival = 0f
            version++
        }
    }

    fun forget(key: String) {
        if (leaving.none { it.key == key }) return
        places.remove(key)
        leaving = leaving.filterNot { it.key == key }
    }

    fun centerOf(key: String): Float = places[key]?.let { it.center + it.centerAhead * (1f - arrival) } ?: 0f

    /** The chip drawn nearest to [position], which may be one on its way out. */
    fun keyAt(position: Float): String? = places.keys.minByOrNull { abs(centerOf(it) - position) }

    fun widthOf(key: String): Float = places[key]?.let { it.chip.width + it.widthAhead * (1f - arrival) } ?: 0f
}

private val ChipHeight = 28.dp
private val ChipGap = 10.dp
private val ChipPadStart = 9.dp
private val ChipPadEnd = 12.dp
private val SignalSlot = 9.dp
private val SignalGap = 6.dp
private val LockSlot = 11.dp
private val LabelMaxWidth = 116.dp
private val GhostWidth = 42.dp

/** How much the tuned chip swells. */
private const val TUNED_SCALE = 1.12f

/** How far past either end the rail stretches before it resists. */
private const val OVERSCROLL_RESISTANCE = 0.32f

/** Empty slots drawn on each side while no one else is around. */
private const val GHOST_SLOTS = 2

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
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = remember(colors.nameFont) {
        // The sans sets narrower than the mono, so it can stand a size larger.
        TextStyle(
            fontFamily = colors.nameFont,
            fontWeight = if (colors.isFlat) FontWeight.Medium else FontWeight.SemiBold,
            fontSize = if (colors.isFlat) 13.sp else 12.sp
        )
    }

    // Chips are as wide as their names, so the rail is laid out before it is drawn.
    val labels = stations.map { it.label }
    val layouts: List<TextLayoutResult> = remember(labels, labelStyle, density) {
        val maxWidth = with(density) { LabelMaxWidth.roundToPx() }
        labels.map { label ->
            textMeasurer.measure(
                text = label,
                style = labelStyle,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
                maxLines = 1,
                constraints = Constraints(maxWidth = maxWidth)
            )
        }
    }
    val privacy = stations.map { it.isPrivate }
    val widths = remember(layouts, privacy, density) {
        with(density) {
            FloatArray(layouts.size) { i ->
                ChipPadStart.toPx() + SignalSlot.toPx() + SignalGap.toPx() + layouts[i].size.width +
                    (if (privacy[i]) LockSlot.toPx() else 0f) + ChipPadEnd.toPx()
            }
        }
    }
    val stops = remember(widths, density) { TunerStops.centers(widths, with(density) { ChipGap.toPx() }) }
    val maxOffset = stops.lastOrNull() ?: 0f

    val rail = remember { TunerRail(start = stops.getOrElse(selectedIndex) { 0f }) }
    val chips = stations.mapIndexed { i, station -> TunerChip(station, layouts[i], widths[i]) }
    // Only looks at where the rail is; dragging it must not compose this again.
    Snapshot.withoutReadObservation { rail.update(chips, stops) }
    LaunchedEffect(rail.version) {
        if (rail.version == 0) return@LaunchedEffect
        animate(0f, 1f, animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) { value, _ ->
            rail.arrival = value
        }
    }
    var interacting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val settleJob = remember { arrayOfNulls<Job>(1) }
    val decay = rememberSplineBasedDecay<Float>()
    val latestStations by rememberUpdatedState(stations)
    val latestStops by rememberUpdatedState(stops)
    val latestSelected by rememberUpdatedState(selectedIndex)
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnFocus by rememberUpdatedState(onFocus)

    // Glide to the tuned chip whenever it is not under the centre for another reason, such as the
    // station a settle was heading for dropping out of the list. Waits for the thumb and re-checks the moment a settle finishes, so the rail always
    // comes to rest under the channel that is actually tuned.
    LaunchedEffect(selectedIndex, stops, interacting) {
        if (interacting) return@LaunchedEffect
        val goal = stops.getOrElse(selectedIndex) { 0f }
        if (abs(rail.offset - goal) > 0.5f) {
            animate(
                rail.travel,
                goal - rail.base,
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 320f)
            ) { value, _ ->
                rail.travel = value
            }
        }
    }

    // Name the chip under the centre as it changes, with a click for each one crossed by hand.
    LaunchedEffect(Unit) {
        var last = -1
        snapshotFlow { TunerStops.nearest(rail.offset, latestStops) }.collect { nearest ->
            if (nearest == last) return@collect
            val first = last == -1
            last = nearest
            latestOnFocus(nearest)
            if (!first && interacting) {
                val live = latestStations.getOrNull(nearest)?.live == true
                haptics.perform(if (live) WalkieHaptic.DETENT_LIVE else WalkieHaptic.DETENT)
            }
        }
    }

    fun settle(target: Int, velocity: Float) {
        val count = latestStations.size
        if (count == 0) return
        val index = target.coerceIn(0, count - 1)
        val goal = latestStops.getOrElse(index) { 0f } - rail.base
        settleJob[0]?.cancel()
        interacting = true
        // Commit at once, so the channel line and the key answer before the rail comes to rest.
        if (index != latestSelected) latestOnSelect(index)
        settleJob[0] = scope.launch {
            var locked = abs(rail.travel - goal) < 1f
            try {
                animate(
                    initialValue = rail.travel,
                    targetValue = goal,
                    initialVelocity = velocity,
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = 240f)
                ) { value, _ ->
                    rail.travel = value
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
        val next = rail.offset - delta
        rail.travel -= if (next < 0f || next > maxOffset) delta * OVERSCROLL_RESISTANCE else delta
    }

    val enabledFraction by animateFloatAsState(
        targetValue = if (enabled) 1f else 0f,
        animationSpec = tween(220),
        label = "walkieTunerEnabled"
    )

    // Newcomers pop in and those who leave fade out; whoever was already here when the sheet opened
    // is simply there.
    val opening = remember { booleanArrayOf(true) }
    val presences = remember { HashMap<String, Animatable<Float, *>>() }
    val lives = remember { HashMap<String, State<Float>>() }
    val stationKeys = stations.mapTo(HashSet()) { it.key }
    // Still changing back from talking, or from searching.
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

    val ghosts = animateFloatAsState(
        targetValue = if (searching) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS),
        label = "walkieTunerGhosts"
    )
    val hasGhosts by remember { derivedStateOf { ghosts.value > 0f } }

    val animated = searching || hasGhosts || isFading || stations.any { it.live }
    val phase = if (animated) {
        val transition = rememberInfiniteTransition(label = "walkieTunerPhase")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2_400, easing = LinearEasing), RepeatMode.Restart),
            label = "walkieTunerPhaseValue"
        )
    } else null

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
                    // Dragging right moves the rail right, which tunes to earlier stations.
                    val railVelocity = -velocity
                    val target = decay.calculateTargetValue(rail.offset, railVelocity)
                    settle(TunerStops.nearest(target, latestStops), railVelocity)
                }
            )
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { position ->
                    val key = rail.keyAt(rail.offset + (position.x - size.width / 2f))
                    val index = latestStations.indexOfFirst { it.key == key }
                    // Someone on their way out can no longer be tuned to.
                    if (index >= 0) settle(index, 0f)
                }
            }
            // The rail fades out at both edges, like a dial disappearing behind a bezel.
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
            val shown = presences[chip.key]?.value ?: 1f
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
                    live = lives[chip.key]?.value ?: 0f,
                    alpha = (dim * shown).coerceIn(0f, 1f),
                    time = time,
                    colors = colors
                )
            }
        }
    }
}

private fun DrawScope.drawChip(
    station: TunerStation,
    layout: TextLayoutResult,
    left: Float,
    width: Float,
    centerY: Float,
    tuned: Float,
    /** From the dot of a silent channel, 0, to the bars of one where someone talks, 1. */
    live: Float,
    alpha: Float,
    time: Float,
    colors: WalkieDeckColors
) {
    val height = ChipHeight.toPx()
    val top = centerY - height / 2f
    val radius = CornerRadius(height / 2f)
    // On the solid chip the dot is mixed toward the label, so any station's colour shows up.
    val tint = if (colors.chipTuned != null) {
        lerp(station.color, lerp(station.color, colors.chipTextTuned, 0.45f), tuned)
    } else {
        station.color
    }
    val dark = colors.isDark

    // Light spilling out of the tuned chip.
    if (tuned > 0.01f && !colors.isFlat) {
        for (ring in 1..3) {
            val spread = ring * 3.dp.toPx()
            drawRoundRect(
                color = tint.copy(alpha = (if (dark) 0.11f else 0.08f) * tuned * alpha / ring),
                topLeft = Offset(left - spread, top - spread),
                size = Size(width + spread * 2f, height + spread * 2f),
                cornerRadius = CornerRadius(radius.x + spread)
            )
        }
    }

    // A capsule at rest; when tuned it is solid, or glass filled with the station's colour.
    val fillTop = lerp(colors.chipFill, colors.chipTuned ?: tint.copy(alpha = if (dark) 0.36f else 0.24f), tuned)
    val fillBottom = lerp(colors.chipFill, colors.chipTuned ?: tint.copy(alpha = if (dark) 0.14f else 0.10f), tuned)
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(fillTop.multiplyAlpha(alpha), fillBottom.multiplyAlpha(alpha)),
            startY = top,
            endY = top + height
        ),
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = radius
    )
    drawRoundRect(
        color = lerp(colors.chipBorder, colors.chipTuned ?: tint.copy(alpha = 0.72f), tuned).multiplyAlpha(alpha),
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = radius,
        style = Stroke(width = 1.dp.toPx())
    )
    if (tuned > 0.01f && !colors.isFlat) {
        // A glint along the top edge, as on curved glass.
        drawRoundRect(
            brush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = (if (dark) 0.28f else 0.7f) * tuned * alpha),
                0.35f to Color.Transparent,
                startY = top,
                endY = top + height
            ),
            topLeft = Offset(left + 1.dp.toPx(), top + 1.dp.toPx()),
            size = Size(width - 2.dp.toPx(), height - 2.dp.toPx()),
            cornerRadius = CornerRadius(radius.x - 1.dp.toPx()),
            style = Stroke(width = 1.dp.toPx())
        )
    }

    // The signal: a lit dot, or dancing bars while someone is talking.
    val slotCenter = Offset(left + ChipPadStart.toPx() + SignalSlot.toPx() / 2f, centerY)
    if (live > 0f) {
        val barWidth = 1.8.dp.toPx()
        for (bar in 0..2) {
            val wave = abs(sin((time * 6f + bar * 0.37f) * PI.toFloat()))
            val barHeight = 3.dp.toPx() + 7.dp.toPx() * wave * live
            val x = slotCenter.x + (bar - 1) * 3.2.dp.toPx()
            drawLine(
                color = tint.copy(alpha = alpha * live),
                start = Offset(x, centerY - barHeight / 2f),
                end = Offset(x, centerY + barHeight / 2f),
                strokeWidth = barWidth,
                cap = StrokeCap.Round
            )
        }
    }
    if (live < 1f) {
        val dot = alpha * (1f - live)
        if (!colors.isFlat) drawCircle(tint.copy(alpha = 0.3f * dot), radius = 5.dp.toPx(), center = slotCenter)
        drawCircle(tint.copy(alpha = dot), radius = 3.dp.toPx(), center = slotCenter)
    }

    val textLeft = left + ChipPadStart.toPx() + SignalSlot.toPx() + SignalGap.toPx()
    val textColor = lerp(colors.chipText, colors.chipTextTuned, tuned)
    drawText(
        textLayoutResult = layout,
        color = textColor.copy(alpha = alpha),
        topLeft = Offset(textLeft, centerY - layout.size.height / 2f)
    )

    if (station.isPrivate) {
        drawLock(
            color = textColor.copy(alpha = 0.75f * alpha),
            left = textLeft + layout.size.width + 4.dp.toPx(),
            centerY = centerY
        )
    }
}

/** A small padlock: a shackle over a solid body. */
internal fun DrawScope.drawLock(color: Color, left: Float, centerY: Float) {
    val bodyWidth = 7.dp.toPx()
    val bodyHeight = 5.dp.toPx()
    val bodyTop = centerY - 0.5.dp.toPx()
    val shackle = 2.3.dp.toPx()
    drawArc(
        color = color,
        startAngle = 180f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(left + bodyWidth / 2f - shackle, bodyTop - shackle * 1.3f + 0.5.dp.toPx()),
        size = Size(shackle * 2f, shackle * 2.6f),
        style = Stroke(width = 1.2.dp.toPx())
    )
    drawRoundRect(
        color = color,
        topLeft = Offset(left, bodyTop),
        size = Size(bodyWidth, bodyHeight),
        cornerRadius = CornerRadius(1.dp.toPx())
    )
}

/** Dashed, softly pulsing slots on both sides of the only station: room for people to arrive. */
private fun DrawScope.drawGhostSlots(
    colors: WalkieDeckColors,
    stationX: Float,
    stationWidth: Float,
    centerY: Float,
    time: Float,
    shown: Float
) {
    val width = GhostWidth.toPx()
    val height = ChipHeight.toPx() - 2.dp.toPx()
    val gap = ChipGap.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
    for (side in intArrayOf(-1, 1)) {
        for (slot in 0 until GHOST_SLOTS) {
            val distance = stationWidth / 2f + gap + width / 2f + slot * (width + gap)
            val x = stationX + side * distance
            val pulse = 0.5f + 0.5f * sin(((time - slot * 0.12f) * 2f * PI).toFloat())
            val alpha = (0.3f + 0.5f * pulse) * shown
            drawRoundRect(
                color = colors.ghost.copy(alpha = alpha),
                topLeft = Offset(x - width / 2f, centerY - height / 2f),
                size = Size(width, height),
                cornerRadius = CornerRadius(height / 2f),
                style = Stroke(width = 1.dp.toPx(), pathEffect = dash)
            )
            for (dot in -1..1) {
                drawCircle(
                    color = colors.ghost.copy(alpha = alpha),
                    radius = 1.2.dp.toPx(),
                    center = Offset(x + dot * 5.dp.toPx(), centerY)
                )
            }
        }
    }
}

private fun Color.multiplyAlpha(factor: Float): Color = copy(alpha = alpha * factor)
