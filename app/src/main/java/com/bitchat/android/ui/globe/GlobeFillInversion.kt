package com.bitchat.android.ui.globe

/**
 * Points on the visible disc where a land fill's projected and geographic insides are
 * compared. They depend only on the view center, so they are unprojected once per frame.
 */
internal class FillProbes {
    val count get() = size
    val discX = FloatArray(SAMPLES.size)
    val discY = FloatArray(SAMPLES.size)
    val latitude = DoubleArray(SAMPLES.size)
    val longitude = DoubleArray(SAMPLES.size)
    private var size = 0
    private var valid = false

    fun invalidate() {
        valid = false
    }

    fun at(centerLat: Double, centerLon: Double): FillProbes {
        if (valid) return this
        size = 0
        for ((nx, ny) in SAMPLES) {
            val location = GlobeMath.unproject(nx.toDouble(), ny.toDouble(), centerLat, centerLon) ?: continue
            discX[size] = nx
            discY[size] = ny
            latitude[size] = location.first
            longitude[size] = location.second
            size++
        }
        valid = true
        return this
    }

    private companion object {
        val SAMPLES = arrayOf(
            0f to 0f,
            -0.5f to 0f,
            0.5f to 0f,
            0f to -0.5f,
            0f to 0.5f,
            -0.35f to -0.35f,
            0.35f to -0.35f,
            -0.35f to 0.35f,
            0.35f to 0.35f
        )
    }
}

/**
 * Orthographic projection can choose the wrong side of the horizon closure for very large rings.
 * A single center-point check is ambiguous for a large polygon and caused an occasional
 * whole-disc fill, so several visible points are compared with the original geographic ring,
 * and the fill is inverted only when the opposite side wins clearly.
 */
internal fun projectedFillNeedsInversion(
    polygon: PointBuffer,
    ring: LandData.Ring,
    cx: Float,
    cy: Float,
    r: Float,
    probes: FillProbes
): Boolean {
    var normalErrors = 0
    var invertedErrors = 0
    for (i in 0 until probes.count) {
        val geographicInside = ringContainsLocation(ring, probes.latitude[i], probes.longitude[i])
        val projectedInside = polygonContains(polygon, cx + probes.discX[i] * r, cy + probes.discY[i] * r)
        if (projectedInside != geographicInside) normalErrors++
        if (!projectedInside != geographicInside) invertedErrors++
    }
    return invertedErrors < normalErrors
}

/**
 * Point-in-ring test in geographic space: counts the ring edges that cross the probe's meridian
 * north of it. Each edge is followed the short way around, so neither the ±180° seam nor the
 * probe's antimeridian creates a false crossing. Casting the ray along a parallel instead wrapped
 * edges near the probe's antimeridian from +180° to -180°, so a Pacific probe saw Europe's coast
 * as crossings and Eurasia "contained" the Pacific, inverting its fill. Matches the iOS globe.
 */
internal fun ringContainsLocation(
    ring: LandData.Ring,
    latitude: Double,
    longitude: Double
): Boolean {
    if (ring.size < 3) return false
    var inside = false
    var previousIndex = ring.size - 1
    for (index in 0 until ring.size) {
        val startLat = ring.coords[previousIndex * 2].toDouble()
        val endLat = ring.coords[index * 2].toDouble()
        val startLon = ring.coords[previousIndex * 2 + 1].toDouble()
        val endLon = ring.coords[index * 2 + 1].toDouble()
        val start = GlobeMath.normalizeLon(startLon - longitude)
        // Unbounded on purpose: the end changes sign relative to the start only when the
        // edge crosses the probe meridian, never when it crosses ±180°.
        val end = start + GlobeMath.normalizeLon(endLon - startLon)
        if ((start > 0.0) != (end > 0.0)) {
            val t = start / (start - end)
            if (startLat + (endLat - startLat) * t > latitude) inside = !inside
        }
        previousIndex = index
    }
    return inside
}
