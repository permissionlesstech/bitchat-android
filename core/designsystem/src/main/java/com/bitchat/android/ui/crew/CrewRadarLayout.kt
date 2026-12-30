package com.bitchat.android.ui.crew

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Something round on the radar that labels keep clear of. */
class RadarObstacle(val center: Offset, val radius: Float)

/** A member's name beside its marker, which takes [markerRadius] around [anchor]. */
class RadarLabel(val anchor: Offset, val markerRadius: Float, val size: Size)

/** Where a member's name goes around its marker, in order of preference. */
enum class RadarLabelSlot { BELOW, ABOVE, RIGHT, LEFT }

/** Places the radar's labels so that they cover neither markers nor one another. */
object CrewRadarLayout {
    /** Screen angles for the ring distances, clockwise from up; they avoid the cardinal letters. */
    val RING_LABEL_ANGLES = listOf(135f, 45f, 225f, 315f)

    /**
     * Puts each label, in order, on the side of its marker that covers the least of
     * [obstacles], of labels placed before it and of what lies outside [bounds]. [previous]
     * wins a tie, so that labels stay put while the radar turns. Labels keep clear of [taken] too,
     * and on an [isRound] radar they stay within the circle inside [bounds].
     */
    fun placeLabels(
        labels: List<RadarLabel>,
        obstacles: List<RadarObstacle>,
        bounds: Rect,
        gap: Float,
        previous: List<RadarLabelSlot?> = emptyList(),
        taken: List<Rect> = emptyList(),
        isRound: Boolean = false
    ): List<Pair<RadarLabelSlot, Rect>> {
        val placed = taken.toMutableList()
        return labels.mapIndexed { index, label ->
            val order = listOfNotNull(previous.getOrNull(index)) + RadarLabelSlot.entries
            order
                .map { slot ->
                    val rect = labelRect(label, slot, gap, bounds)
                    slot to if (isRound) intoCircle(rect, bounds.center, bounds.minDimension / 2) else rect
                }
                .minBy { (_, rect) -> cost(rect, obstacles, placed, bounds) }
                .also { placed += it.second }
        }
    }

    /**
     * The angle of [RING_LABEL_ANGLES] at which the ring distances, laid out by [rectsAt],
     * cover the least; [previous] wins a tie.
     */
    fun ringLabelAngle(
        rectsAt: (Float) -> List<Rect>,
        obstacles: List<RadarObstacle>,
        labels: List<Rect>,
        bounds: Rect,
        previous: Float?
    ): Float = (listOfNotNull(previous) + RING_LABEL_ANGLES).minBy { angle ->
        rectsAt(angle).sumOf { cost(it, obstacles, labels, bounds).toDouble() }
    }

    /** A ring distance where ring [distance] crosses [angle], beside the ring line. */
    fun ringLabelRect(center: Offset, distance: Float, angle: Float, size: Size, gap: Float): Rect {
        val radians = Math.toRadians(angle.toDouble())
        val x = center.x + (sin(radians) * distance).toFloat()
        val y = center.y - (cos(radians) * distance).toFloat()
        val left = if (sin(radians) >= 0) x + gap else x - gap - size.width
        return Rect(Offset(left, y - size.height / 2), size)
    }

    /** [rect] moved, sideways if that will do, until all of it lies in the circle around [center]. */
    fun intoCircle(rect: Rect, center: Offset, radius: Float): Rect {
        fun halfChord(distance: Float) = sqrt(max(0f, radius * radius - distance * distance))
        val halfHeight = halfChord(rect.width / 2)
        val top = rect.top.coerceIn(
            center.y - halfHeight, max(center.y - halfHeight, center.y + halfHeight - rect.height)
        )
        val farthest = max(center.y - top, top + rect.height - center.y)
        val halfWidth = halfChord(farthest)
        val left = rect.left.coerceIn(
            center.x - halfWidth, max(center.x - halfWidth, center.x + halfWidth - rect.width)
        )
        return Rect(Offset(left, top), rect.size)
    }

    private fun labelRect(label: RadarLabel, slot: RadarLabelSlot, gap: Float, bounds: Rect): Rect {
        val (x, y) = label.anchor
        val reach = label.markerRadius + gap
        val (width, height) = label.size
        val topLeft = when (slot) {
            RadarLabelSlot.BELOW -> Offset(x - width / 2, y + reach)
            RadarLabelSlot.ABOVE -> Offset(x - width / 2, y - reach - height)
            RadarLabelSlot.RIGHT -> Offset(x + reach, y - height / 2)
            RadarLabelSlot.LEFT -> Offset(x - reach - width, y - height / 2)
        }
        // Slid back inside where it can be, never off the canvas.
        return Rect(
            Offset(
                topLeft.x.coerceIn(bounds.left, max(bounds.left, bounds.right - width)),
                topLeft.y.coerceIn(bounds.top, max(bounds.top, bounds.bottom - height))
            ),
            label.size
        )
    }

    /** How much of [rect] covers something: an area, so that the least covering side wins. */
    private fun cost(rect: Rect, obstacles: List<RadarObstacle>, labels: List<Rect>, bounds: Rect): Float {
        var cost = rect.area() - rect.intersectOrEmpty(bounds).area()
        labels.forEach { cost += rect.intersectOrEmpty(it).area() }
        obstacles.forEach { obstacle ->
            if (rect.touches(obstacle)) {
                val box = Rect(obstacle.center, obstacle.radius)
                // At least a little, so that a corner just touching a marker still counts.
                cost += max(rect.intersectOrEmpty(box).area(), 1f)
            }
        }
        return cost
    }

    private fun Rect.touches(obstacle: RadarObstacle): Boolean {
        val nearestX = obstacle.center.x.coerceIn(left, right)
        val nearestY = obstacle.center.y.coerceIn(top, bottom)
        val dx = obstacle.center.x - nearestX
        val dy = obstacle.center.y - nearestY
        return dx * dx + dy * dy < obstacle.radius * obstacle.radius
    }

    private fun Rect.intersectOrEmpty(other: Rect): Rect {
        val left = max(left, other.left)
        val top = max(top, other.top)
        val right = min(right, other.right)
        val bottom = min(bottom, other.bottom)
        return if (left < right && top < bottom) Rect(left, top, right, bottom) else Rect.Zero
    }

    private fun Rect.area(): Float = width * height
}
