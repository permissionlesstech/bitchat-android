package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.text.TextLayoutResult
import com.bitchat.android.ui.theme.BitchatMotion
import kotlin.math.abs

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

/** The rail with [chips] on it at their [stops]; it starts out at the tuned one. */
@Composable
internal fun rememberTunerRail(chips: List<TunerChip>, stops: FloatArray, selectedIndex: Int): TunerRail {
    val rail = remember { TunerRail(start = stops.getOrElse(selectedIndex) { 0f }) }
    // Only looks at where the rail is; dragging it must not compose this again.
    Snapshot.withoutReadObservation { rail.update(chips, stops) }
    LaunchedEffect(rail.version) {
        if (rail.version == 0) return@LaunchedEffect
        animate(0f, 1f, animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) { value, _ ->
            rail.arrival = value
        }
    }
    return rail
}
