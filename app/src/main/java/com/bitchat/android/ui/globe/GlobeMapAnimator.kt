package com.bitchat.android.ui.globe

import com.bitchat.android.geohash.Geohash
import kotlin.math.abs
import kotlin.math.exp

/** Where the name of the selected cell can stand. */
internal enum class NameSlot { MIDDLE, BELOW, ABOVE }

/** A geohash cell on the map: how much there is of its frame and of its name, each 0 to 1. */
internal class GlobeCell(val geohash: String) {
    /** Decoded once: the map asks for it on every frame. */
    val bounds: Geohash.Bounds = Geohash.decodeToBounds(geohash)
    val latitude: Double = (bounds.latMin + bounds.latMax) / 2
    val longitude: Double = (bounds.lonMin + bounds.lonMax) / 2

    var isSelected = false
    var isNeighbor = false

    /** Its frame as the selected cell, and as one of the grid around that. */
    var selectedFrame = 0f
    var neighborFrame = 0f

    /** Its name as the selected cell, and the small one of a neighbour. */
    var name = 0f
    var smallName = 0f

    var slot = NameSlot.MIDDLE

    /** How far the name still is from its slot, in px. */
    var slide = 0f

    /** Measured once, as they never change; NaN until then. */
    var nameWidth = Float.NaN
    var smallNameWidth = Float.NaN

    val isGone: Boolean
        get() = !isSelected && !isNeighbor &&
            selectedFrame == 0f && neighborFrame == 0f && name == 0f && smallName == 0f
}

/** Of a city that this frame does not have on screen, and of one whose dot is gone but whose name is not. */
internal const val OFF_SCREEN = -2
internal const val NO_DOT = -1

/** What the map knows of its cities from frame to frame, by their place in the list. */
internal class CityTracks(count: Int) {
    /** Of all dots, as the cities load after the land. */
    var dots = 0f

    /** The name on the right and on the left of its dot. Both, while it changes sides. */
    val right = FloatArray(count)
    val left = FloatArray(count)
    val isLeft = BooleanArray(count)

    /** Where this frame has the city, and the box of its dot in the [LabelPlacer]. */
    val x = FloatArray(count)
    val y = FloatArray(count)
    val depth = FloatArray(count)
    val dot = IntArray(count)

    /** Measured once; NaN until then. */
    val nameWidth = FloatArray(count) { Float.NaN }

    /** Whether the last frame had any name, which may have to fade out now. */
    var hasNames = false

    fun isNamed(index: Int): Boolean = right[index] > 0f || left[index] > 0f

    fun hideName(index: Int) {
        right[index] = 0f
        left[index] = 0f
    }
}

/**
 * Eases what the map decides anew on every frame, so that nothing on it blinks: the frames of the
 * selected cell and its neighbours, their names, and those of the cities.
 *
 * Each frame says what it wants; the values here follow it over [FADE_NANOS]. A name that is shown
 * may come a little closer to others than a new one, and stays on its side while there is room, so
 * it does not flicker at the edge of fitting. A frame allocates nothing unless the selection moves.
 *
 * [durationScale] is the system animator scale; 0 (Remove animations) makes every change instant.
 */
internal class GlobeMapAnimator(private val durationScale: Float = 1f) {
    /** True while this frame is not the last one of a change, so the map has to draw another. */
    var isAnimating = false
        private set

    /** The framed cells and those on their way out, the oldest first. */
    val cells = ArrayList<GlobeCell>()
    var selectedCell: GlobeCell? = null
        private set
    var cities = CityTracks(0)
        private set

    private var cityList: List<LandData.City>? = null
    private var lastFrameNanos = 0L
    private var fadeStep = 1f
    private var slideLeft = 0f

    fun beginFrame(nowNanos: Long) {
        // The first frame shows everything as it is: the globe itself fades in.
        val isInstant = durationScale <= 0f || lastFrameNanos == 0L
        val elapsed = easingStepNanos(lastFrameNanos, nowNanos, isAnimating).toFloat()
        lastFrameNanos = nowNanos
        fadeStep = if (isInstant) 1f else elapsed / (FADE_NANOS * durationScale)
        slideLeft = if (isInstant) 0f else exp(-elapsed / (SLIDE_TIME_CONSTANT_NANOS * durationScale))
        isAnimating = false
    }

    /** One frame's step from [current] to [target], both 0 to 1. */
    fun ease(current: Float, target: Float): Float {
        val next = if (current < target) {
            (current + fadeStep).coerceAtMost(target)
        } else {
            (current - fadeStep).coerceAtLeast(target)
        }
        if (next != target) isAnimating = true
        return next
    }

    private fun settle(distance: Float): Float {
        val next = distance * slideLeft
        if (abs(next) < SETTLED_PX) return 0f
        isAnimating = true
        return next
    }

    /** Frames [selected] and the cells around it, and lets go of the ones framed before. */
    fun updateCells(selected: String) {
        if (selected != selectedCell?.geohash.orEmpty()) moveSelection(selected)
        for (index in cells.indices.reversed()) {
            val cell = cells[index]
            if (cell.isGone) {
                cells.removeAt(index)
                continue
            }
            cell.selectedFrame = ease(cell.selectedFrame, if (cell.isSelected) 1f else 0f)
            cell.neighborFrame = ease(cell.neighborFrame, if (cell.isNeighbor) 1f else 0f)
        }
    }

    private fun moveSelection(selected: String) {
        cells.forEach {
            it.isSelected = false
            it.isNeighbor = false
        }
        selectedCell = null
        if (selected.isEmpty()) return
        selectedCell = cell(selected).also { it.isSelected = true }
        Geohash.neighborsSamePrecision(selected).forEach { if (it != selected) cell(it).isNeighbor = true }
        // A flight selects a cell on nearly every frame. The oldest are all but gone by then.
        var index = 0
        while (cells.size > MAX_CELLS && index < cells.size) {
            val cell = cells[index]
            if (cell.isSelected || cell.isNeighbor) index++ else cells.removeAt(index)
        }
    }

    private fun cell(geohash: String): GlobeCell =
        cells.firstOrNull { it.geohash == geohash } ?: GlobeCell(geohash).also(cells::add)

    /**
     * Eases the name of [cell] in while it is the selected one and has room: in the [middle] of the
     * cell, else [below] or [above] the crosshair. Returns the y to draw it at.
     */
    fun placeName(
        cell: GlobeCell,
        labels: LabelPlacer,
        x: Float,
        halfWidth: Float,
        halfHeight: Float,
        middle: Float,
        below: Float,
        above: Float,
        tolerance: Float
    ): Float {
        val isShown = cell.name > 0f
        fun y(slot: NameSlot) = when (slot) {
            NameSlot.MIDDLE -> middle
            NameSlot.BELOW -> below
            NameSlot.ABOVE -> above
        }
        fun fits(slot: NameSlot) = labels.claim(
            x - halfWidth, y(slot) - halfHeight, x + halfWidth, y(slot) + halfHeight,
            tolerance = if (isShown && slot == cell.slot) tolerance else 0f
        )
        val slot = when {
            !cell.isSelected -> null
            fits(NameSlot.MIDDLE) -> NameSlot.MIDDLE
            isShown && cell.slot != NameSlot.MIDDLE && fits(cell.slot) -> cell.slot
            fits(NameSlot.BELOW) -> NameSlot.BELOW
            fits(NameSlot.ABOVE) -> NameSlot.ABOVE
            else -> null
        }
        if (!isShown) cell.slide = 0f
        if (slot != null) {
            // Measured from its slot, so that a name in the middle never trails behind its cell.
            if (isShown) cell.slide += y(cell.slot) - y(slot)
            cell.slot = slot
        }
        cell.slide = settle(cell.slide)
        cell.name = ease(cell.name, if (slot != null) 1f else 0f)
        return y(cell.slot) + cell.slide
    }

    /** Eases the small name of [cell] in while it is a neighbour and there is room in its middle. */
    fun placeSmallName(
        cell: GlobeCell,
        labels: LabelPlacer,
        x: Float,
        y: Float,
        halfWidth: Float,
        halfHeight: Float,
        tolerance: Float
    ) {
        val fits = cell.isNeighbor && labels.claim(
            x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight,
            tolerance = if (cell.smallName > 0f) tolerance else 0f
        )
        cell.smallName = ease(cell.smallName, if (fits) 1f else 0f)
    }

    /** The tracks of [list], new ones when it is another list. */
    fun updateCities(list: List<LandData.City>): CityTracks {
        if (list !== cityList) {
            cityList = list
            cities = CityTracks(list.size)
        }
        cities.dots = ease(cities.dots, if (list.isEmpty()) 0f else 1f)
        return cities
    }

    /**
     * Eases the name of a city in while it [isWanted] and there is room for it beside its dot: on
     * the side it is on, else on the other. A new one tries the right first.
     */
    fun placeCityName(
        index: Int,
        isWanted: Boolean,
        labels: LabelPlacer,
        /** From the middle of the dot to the name. */
        gap: Float,
        top: Float,
        bottom: Float,
        screenWidth: Float,
        tolerance: Float
    ) {
        val tracks = cities
        val isShown = tracks.isNamed(index)
        val width = tracks.nameWidth[index]
        val own = tracks.dot[index]
        fun fits(isLeft: Boolean): Boolean {
            val from = if (isLeft) tracks.x[index] - gap - width else tracks.x[index] + gap
            return from >= 0f && from + width <= screenWidth && labels.claim(
                from, top, from + width, bottom, own,
                tolerance = if (isShown && isLeft == tracks.isLeft[index]) tolerance else 0f
            )
        }
        val current = isShown && tracks.isLeft[index]
        var isPlaced = false
        if (isWanted) {
            if (fits(current)) {
                isPlaced = true
                tracks.isLeft[index] = current
            } else if (fits(!current)) {
                isPlaced = true
                tracks.isLeft[index] = !current
            }
        }
        tracks.right[index] = ease(tracks.right[index], if (isPlaced && !tracks.isLeft[index]) 1f else 0f)
        tracks.left[index] = ease(tracks.left[index], if (isPlaced && tracks.isLeft[index]) 1f else 0f)
    }

    companion object {
        private const val FADE_NANOS = 150_000_000f
        private const val SLIDE_TIME_CONSTANT_NANOS = 70_000_000f
        private const val SETTLED_PX = 0.3f
        const val MAX_CELLS = 45
    }
}

/**
 * How much time a frame eases by. The first one after a rest counts as a single frame, however long
 * the rest was, or a change would begin with a jump.
 */
internal fun easingStepNanos(lastNanos: Long, nowNanos: Long, wasAnimating: Boolean): Long =
    if (lastNanos == 0L) 0L else (nowNanos - lastNanos).coerceIn(0L, if (wasAnimating) MAX_STEP_NANOS else FRAME_NANOS)

private const val FRAME_NANOS = 16_000_000L
private const val MAX_STEP_NANOS = 100_000_000L

/**
 * How much there is of the dots of cities of this [rank] at this [zoom], 0 to 1. The smaller ones
 * come in over a stretch of zoom, not all at once.
 */
internal fun cityRankAlpha(rank: Int, zoom: Float): Float {
    val from = when {
        rank <= 1 -> return 1f
        rank <= 3 -> 2f
        rank <= 4 -> 8f
        else -> 40f
    }
    val t = ((zoom / from - 1f) / CITY_FADE_ZOOM).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** Of the zoom a rank starts at. */
private const val CITY_FADE_ZOOM = 0.35f
