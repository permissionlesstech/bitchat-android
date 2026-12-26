package com.bitchat.android.ui.globe

import androidx.compose.ui.graphics.Path
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal class ClipRect(
    var left: Float = 0f,
    var top: Float = 0f,
    var right: Float = 0f,
    var bottom: Float = 0f
) {
    fun set(left: Float, top: Float, right: Float, bottom: Float) {
        this.left = left
        this.top = top
        this.right = right
        this.bottom = bottom
    }

    fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
}

/** Interleaved (x, y) points in a growable array that is reused across frames. */
internal class PointBuffer(initialCapacity: Int = 64) {
    var coords = FloatArray(initialCapacity * 2)
        private set
    var size = 0
        private set

    fun clear() {
        size = 0
    }

    fun add(x: Float, y: Float) {
        val index = size * 2
        if (index + 2 > coords.size) coords = coords.copyOf(maxOf(coords.size * 2, 16))
        coords[index] = x
        coords[index + 1] = y
        size++
    }

    fun x(i: Int): Float = coords[i * 2]
    fun y(i: Int): Float = coords[i * 2 + 1]
}

/**
 * Builds a fill polygon for a projected ring (x, y, cosC triples) by clamping back-facing
 * points onto the limb and inserting horizon arc steps between consecutive limb points, so the
 * result approximates (polygon ∩ visible disc) without self-intersecting chords.
 */
internal fun buildFillPolygon(
    points: FloatArray,
    n: Int,
    cx: Float,
    cy: Float,
    r: Float,
    out: PointBuffer
) {
    out.clear()
    var hasPrevLimb = false
    var prevLimbAngle = 0f
    var hasFirstLimb = false
    var firstLimbAngle = 0f

    for (i in 0 until n) {
        val x = points[i * 3]
        val y = points[i * 3 + 1]
        if (points[i * 3 + 2] > FRONT_COS) {
            out.add(cx + x * r, cy + y * r)
            hasPrevLimb = false
        } else {
            val len = sqrt(x * x + y * y)
            val lx: Float
            val ly: Float
            if (len > 1e-6f) {
                lx = x / len
                ly = y / len
            } else {
                lx = 0f
                ly = -1f
            }
            val angle = atan2(ly, lx)
            if (hasPrevLimb) addHorizonArc(out, prevLimbAngle, angle, cx, cy, r)
            if (!hasFirstLimb) {
                hasFirstLimb = true
                firstLimbAngle = angle
            }
            out.add(cx + lx * r, cy + ly * r)
            hasPrevLimb = true
            prevLimbAngle = angle
        }
    }
    // Wrap-around arc when the ring both ends and starts on the limb.
    if (hasPrevLimb && hasFirstLimb && n > 0 && points[2] <= FRONT_COS) {
        addHorizonArc(out, prevLimbAngle, firstLimbAngle, cx, cy, r)
    }
}

private const val TWO_PI = (2 * Math.PI).toFloat()
private const val PI_F = Math.PI.toFloat()

private fun addHorizonArc(out: PointBuffer, from: Float, to: Float, cx: Float, cy: Float, r: Float) {
    var d = to - from
    while (d > PI_F) d -= TWO_PI
    while (d < -PI_F) d += TWO_PI
    val steps = (abs(d) / 0.04f).toInt().coerceIn(1, 64)
    for (s in 1 until steps) {
        val a = from + d * s / steps
        out.add(cx + cos(a) * r, cy + sin(a) * r)
    }
}

/**
 * Sutherland–Hodgman clip of [input] to [rect], using [a] and [b] as scratch. Returns the buffer
 * holding the result, which is [input] itself when nothing needed clipping.
 */
internal fun clipPolygon(input: PointBuffer, rect: ClipRect, a: PointBuffer, b: PointBuffer): PointBuffer {
    var inside = true
    for (i in 0 until input.size) {
        if (!rect.contains(input.x(i), input.y(i))) {
            inside = false
            break
        }
    }
    if (inside) return input
    clipEdge(input, a, CLIP_LEFT, rect.left)
    clipEdge(a, b, CLIP_RIGHT, rect.right)
    clipEdge(b, a, CLIP_TOP, rect.top)
    clipEdge(a, b, CLIP_BOTTOM, rect.bottom)
    return b
}

private const val CLIP_LEFT = 0
private const val CLIP_RIGHT = 1
private const val CLIP_TOP = 2
private const val CLIP_BOTTOM = 3

private fun isInside(edge: Int, bound: Float, x: Float, y: Float): Boolean = when (edge) {
    CLIP_LEFT -> x >= bound
    CLIP_RIGHT -> x <= bound
    CLIP_TOP -> y >= bound
    else -> y <= bound
}

private fun clipEdge(input: PointBuffer, output: PointBuffer, edge: Int, bound: Float) {
    output.clear()
    val n = input.size
    if (n == 0) return
    var sx = input.x(n - 1)
    var sy = input.y(n - 1)
    var sIn = isInside(edge, bound, sx, sy)
    for (i in 0 until n) {
        val ex = input.x(i)
        val ey = input.y(i)
        val eIn = isInside(edge, bound, ex, ey)
        if (eIn != sIn) {
            if (edge == CLIP_LEFT || edge == CLIP_RIGHT) {
                val t = (bound - sx) / (ex - sx)
                output.add(bound, sy + t * (ey - sy))
            } else {
                val t = (bound - sy) / (ey - sy)
                output.add(sx + t * (ex - sx), bound)
            }
        }
        if (eIn) output.add(ex, ey)
        sx = ex
        sy = ey
        sIn = eIn
    }
}

/**
 * Appends [polygon] as a closed contour. With [counterClockwise] set, the contour is wound
 * that way regardless of its source order, so overlapping contours union under non-zero fill.
 */
internal fun Path.addPolygon(polygon: PointBuffer, counterClockwise: Boolean?) {
    val n = polygon.size
    if (n < 3) return
    val reverse = counterClockwise != null &&
        (signedArea(polygon) > 0f) != counterClockwise
    if (reverse) {
        moveTo(polygon.x(n - 1), polygon.y(n - 1))
        for (i in n - 2 downTo 0) lineTo(polygon.x(i), polygon.y(i))
    } else {
        moveTo(polygon.x(0), polygon.y(0))
        for (i in 1 until n) lineTo(polygon.x(i), polygon.y(i))
    }
    close()
}

/** Shoelace area; positive for counter-clockwise winding in a y-up frame. */
internal fun signedArea(polygon: PointBuffer): Float {
    var sum = 0.0
    val n = polygon.size
    var px = polygon.x(n - 1)
    var py = polygon.y(n - 1)
    for (i in 0 until n) {
        val x = polygon.x(i)
        val y = polygon.y(i)
        sum += px.toDouble() * y - x.toDouble() * py
        px = x
        py = y
    }
    return (sum / 2.0).toFloat()
}

internal fun polygonContains(polygon: PointBuffer, x: Float, y: Float): Boolean {
    val n = polygon.size
    if (n < 3) return false
    var inside = false
    var px = polygon.x(n - 1)
    var py = polygon.y(n - 1)
    for (i in 0 until n) {
        val qx = polygon.x(i)
        val qy = polygon.y(i)
        if ((qy > y) != (py > y)) {
            val intersectionX = (px - qx) * (y - qy) / (py - qy) + qx
            if (x < intersectionX) inside = !inside
        }
        px = qx
        py = qy
    }
    return inside
}
