package com.bitchat.android.ui.globe

import androidx.compose.ui.graphics.Path
import kotlin.math.sqrt

/**
 * Consecutive visible points further apart than this (squared, in globe radii) are a polygon
 * jumping across the view, such as Antarctica's closure along the antimeridian, not an edge.
 */
private const val MAX_EDGE_SQUARED = 1.2f

/** Receives the clipped segments of projected lines. */
internal interface SegmentSink {
    /** Adds a segment, continuing the current polyline when it starts where the last one ended. */
    fun segment(x0: Float, y0: Float, x1: Float, y1: Float)

    /** Ends the current polyline. */
    fun lift()
}

/**
 * Walks a projected line (x, y, cosC triples in globe radii) and emits the parts on the near
 * hemisphere as screen-space segments. A segment that turns over the horizon is cut where it
 * crosses the limb, so outlines run right up to the globe's edge.
 */
internal fun SegmentSink.addProjectedLine(
    points: FloatArray,
    n: Int,
    closed: Boolean,
    cx: Float,
    cy: Float,
    r: Float,
    clip: ClipRect
) {
    if (n < 2) return
    lift()
    for (i in (if (closed) 0 else 1) until n) {
        val prev = if (i == 0) n - 1 else i - 1
        val prevCos = points[prev * 3 + 2]
        val curCos = points[i * 3 + 2]
        val prevFront = prevCos > FRONT_COS
        val curFront = curCos > FRONT_COS
        if (!prevFront && !curFront) {
            lift()
            continue
        }
        var ax = points[prev * 3]
        var ay = points[prev * 3 + 1]
        var bx = points[i * 3]
        var by = points[i * 3 + 1]
        if (!prevFront) {
            val t = limbFraction(curCos, prevCos)
            ax = bx + (ax - bx) * t
            ay = by + (ay - by) * t
            val len = sqrt(ax * ax + ay * ay)
            if (len > 1e-6f) {
                ax /= len
                ay /= len
            }
        } else if (!curFront) {
            val t = limbFraction(prevCos, curCos)
            bx = ax + (bx - ax) * t
            by = ay + (by - ay) * t
            val len = sqrt(bx * bx + by * by)
            if (len > 1e-6f) {
                bx /= len
                by /= len
            }
        }
        val dx = bx - ax
        val dy = by - ay
        if (dx * dx + dy * dy > MAX_EDGE_SQUARED) {
            lift()
            continue
        }
        clipSegment(cx + ax * r, cy + ay * r, cx + bx * r, cy + by * r, clip)
        if (!curFront) lift()
    }
}

/** How far from the front point toward the back one the chord crosses the horizon plane. */
private fun limbFraction(frontCos: Float, backCos: Float): Float {
    val denominator = frontCos - backCos
    return if (denominator <= 0f) 1f else (frontCos / denominator).coerceIn(0f, 1f)
}

/** Liang–Barsky clip of a segment to [clip]; emits the visible part, if any. */
private fun SegmentSink.clipSegment(
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    clip: ClipRect
) {
    if (clip.contains(x0, y0) && clip.contains(x1, y1)) {
        segment(x0, y0, x1, y1)
        return
    }
    val dx = x1 - x0
    val dy = y1 - y0
    var u1 = 0f
    var u2 = 1f
    // Each edge: p is the direction toward outside, q the distance from the start to the edge.
    for (edge in 0 until 4) {
        val p: Float
        val q: Float
        when (edge) {
            0 -> { p = -dx; q = x0 - clip.left }
            1 -> { p = dx; q = clip.right - x0 }
            2 -> { p = -dy; q = y0 - clip.top }
            else -> { p = dy; q = clip.bottom - y0 }
        }
        if (p == 0f) {
            if (q < 0f) {
                lift()
                return
            }
            continue
        }
        val ratio = q / p
        if (p < 0f) {
            if (ratio > u2) {
                lift()
                return
            }
            if (ratio > u1) u1 = ratio
        } else {
            if (ratio < u1) {
                lift()
                return
            }
            if (ratio < u2) u2 = ratio
        }
    }
    if (u1 > 0f) lift()
    segment(x0 + u1 * dx, y0 + u1 * dy, x0 + u2 * dx, y0 + u2 * dy)
    if (u2 < 1f) lift()
}

/** Builds stroked polylines into one reused [path]. */
internal class SegmentPath : SegmentSink {
    val path = Path()
    private var penX = 0f
    private var penY = 0f
    private var hasPen = false

    fun reset() {
        path.rewind()
        hasPen = false
    }

    override fun segment(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (!hasPen || x0 != penX || y0 != penY) path.moveTo(x0, y0)
        path.lineTo(x1, y1)
        penX = x1
        penY = y1
        hasPen = true
    }

    override fun lift() {
        hasPen = false
    }
}
