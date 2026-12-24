package com.bitchat.android.ui.globe

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.bitchat.android.geohash.Geohash

/** Straight pieces that stand in for one side of the selected cell, which curves on the globe. */
private const val FRAME_STEPS = 12

/**
 * Keeps map labels apart: each one claims its box, and a box that touches one already claimed, or
 * anything blocked before, is refused. Boxes live in one array that is reused across frames, since
 * this runs on every frame of a moving map.
 */
internal class LabelPlacer {
    private var boxes = FloatArray(64 * 4)
    private var count = 0
    private var pad = 0f

    fun reset(obstacles: Collection<Rect>, origin: Offset, padding: Float) {
        count = 0
        pad = padding
        obstacles.forEach {
            block(it.left - origin.x, it.top - origin.y, it.right - origin.x, it.bottom - origin.y)
        }
    }

    /** Keeps labels out of this box. Returns its index, for the label that belongs to it. */
    fun block(left: Float, top: Float, right: Float, bottom: Float): Int {
        val at = count * 4
        if (at == boxes.size) boxes = boxes.copyOf(boxes.size * 2)
        boxes[at] = left
        boxes[at + 1] = top
        boxes[at + 2] = right
        boxes[at + 3] = bottom
        return count++
    }

    /**
     * True, and the box is now taken, when nothing is in its way. [own] is the index of a blocked
     * box the label may touch, such as the dot it names.
     */
    fun claim(left: Float, top: Float, right: Float, bottom: Float, own: Int = -1): Boolean {
        for (index in 0 until count) {
            if (index == own) continue
            val at = index * 4
            if (left - pad < boxes[at + 2] && right + pad > boxes[at] &&
                top - pad < boxes[at + 3] && bottom + pad > boxes[at + 1]
            ) {
                return false
            }
        }
        block(left, top, right, bottom)
        return true
    }
}

/** Blocks the outline of [cell], piece by piece, so that no name is crossed by it. */
internal fun LabelPlacer.blockFrame(
    cell: String,
    cx: Float, cy: Float, r: Float,
    cLat: Double, cLon: Double
) {
    val bounds = Geohash.decodeToBounds(cell)
    fun side(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double) {
        var lastX = Float.NaN
        var lastY = Float.NaN
        for (step in 0..FRAME_STEPS) {
            val t = step / FRAME_STEPS.toDouble()
            val point = GlobeMath.project(
                fromLat + (toLat - fromLat) * t, fromLon + (toLon - fromLon) * t, cLat, cLon
            )
            if (point == null || point.cosC < 0.03f) {
                lastX = Float.NaN
                continue
            }
            val x = cx + point.x * r
            val y = cy + point.y * r
            if (!lastX.isNaN()) block(minOf(lastX, x), minOf(lastY, y), maxOf(lastX, x), maxOf(lastY, y))
            lastX = x
            lastY = y
        }
    }
    side(bounds.latMin, bounds.lonMin, bounds.latMin, bounds.lonMax)
    side(bounds.latMax, bounds.lonMin, bounds.latMax, bounds.lonMax)
    side(bounds.latMin, bounds.lonMin, bounds.latMax, bounds.lonMin)
    side(bounds.latMin, bounds.lonMax, bounds.latMax, bounds.lonMax)
}
