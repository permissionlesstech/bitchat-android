package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** How far past either end the rail stretches before it resists. */
private const val OVERSCROLL_RESISTANCE = 0.32f

/** Everything that moves the rail: the thumb, a settle onto a chip, a glide back. */
@Stable
internal class TunerMotion(
    private val rail: TunerRail,
    selectedIndex: State<Int>,
    stations: State<List<TunerStation>>,
    stops: State<FloatArray>,
    onSelect: State<(Int) -> Unit>,
    private val haptics: WalkieHaptics,
    private val scope: CoroutineScope
) {
    private val selectedIndex by selectedIndex
    private val stations by stations
    private val stops by stops
    private val onSelect by onSelect
    private var settleJob: Job? = null

    /** True from the first touch until the rail has settled. */
    var interacting by mutableStateOf(false)
        private set

    fun grab() {
        settleJob?.cancel()
        interacting = true
    }

    fun drag(delta: Float) {
        val next = rail.offset - delta
        val maxOffset = stops.lastOrNull() ?: 0f
        rail.travel -= if (next < 0f || next > maxOffset) delta * OVERSCROLL_RESISTANCE else delta
    }

    /** Coasts on from a flick, onto the chip nearest to where it would have stopped. */
    fun release(velocity: Float, decay: DecayAnimationSpec<Float>) {
        // Dragging right moves the rail right, which tunes to earlier stations.
        val railVelocity = -velocity
        val target = decay.calculateTargetValue(rail.offset, railVelocity)
        settle(TunerStops.nearest(target, stops), railVelocity)
    }

    fun tap(fromCenter: Float) {
        val key = rail.keyAt(rail.offset + fromCenter)
        val index = stations.indexOfFirst { it.key == key }
        // Someone on their way out can no longer be tuned to.
        if (index >= 0) settle(index, 0f)
    }

    /** Tunes [by] stations on from the current one. */
    fun step(by: Int) = settle(selectedIndex + by, 0f)

    private fun settle(target: Int, velocity: Float) {
        val count = stations.size
        if (count == 0) return
        val index = target.coerceIn(0, count - 1)
        val goal = stops.getOrElse(index) { 0f } - rail.base
        settleJob?.cancel()
        interacting = true
        // Commit at once, so the channel line and the key answer before the rail comes to rest.
        if (index != selectedIndex) onSelect(index)
        settleJob = scope.launch {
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

    suspend fun glideTo(goal: Float) {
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
}

@Composable
internal fun rememberTunerMotion(
    rail: TunerRail,
    stations: List<TunerStation>,
    selectedIndex: Int,
    stops: FloatArray,
    haptics: WalkieHaptics,
    onSelect: (Int) -> Unit,
    onFocus: (Int) -> Unit
): TunerMotion {
    val scope = rememberCoroutineScope()
    val latestStations = rememberUpdatedState(stations)
    val latestStops = rememberUpdatedState(stops)
    val latestSelected = rememberUpdatedState(selectedIndex)
    val latestOnSelect = rememberUpdatedState(onSelect)
    val latestOnFocus by rememberUpdatedState(onFocus)
    val motion = remember {
        TunerMotion(rail, latestSelected, latestStations, latestStops, latestOnSelect, haptics, scope)
    }

    // Glide to the tuned chip whenever it is not under the centre for another reason, such as the
    // station a settle was heading for dropping out of the list. Waits for the thumb and re-checks
    // the moment a settle finishes, so the rail always comes to rest under the channel that is
    // actually tuned.
    LaunchedEffect(selectedIndex, stops, motion.interacting) {
        if (motion.interacting) return@LaunchedEffect
        motion.glideTo(stops.getOrElse(selectedIndex) { 0f })
    }

    // Name the chip under the centre as it changes, with a click for each one crossed by hand.
    LaunchedEffect(Unit) {
        var last = -1
        snapshotFlow { TunerStops.nearest(rail.offset, latestStops.value) }.collect { nearest ->
            if (nearest == last) return@collect
            val first = last == -1
            last = nearest
            latestOnFocus(nearest)
            if (!first && motion.interacting) {
                val live = latestStations.value.getOrNull(nearest)?.live == true
                haptics.perform(if (live) WalkieHaptic.DETENT_LIVE else WalkieHaptic.DETENT)
            }
        }
    }
    return motion
}
