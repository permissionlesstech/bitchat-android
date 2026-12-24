package com.bitchat.android.ui.globe

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.bitchat.android.geohash.Geohash
import kotlin.math.ceil

/**
 * Draws the globe's vector geometry: graticule, land, coastlines, country borders and the
 * geohash grid.
 *
 * Every frame draws the same full detail, moving or not, so nothing flickers in and out while
 * dragging. That is affordable because a frame allocates nothing per point: projected points,
 * fill polygons and clip buffers are primitive arrays reused across frames, and each layer of
 * geometry is batched into a handful of reused paths instead of one path per ring or run.
 */
internal class GlobeRenderer {
    private val clip = ClipRect()
    private var projected = FloatArray(3 * 256)
    private val polygon = PointBuffer(512)
    private val clipBufferA = PointBuffer(512)
    private val clipBufferB = PointBuffer(512)
    private val probes = FillProbes()

    private val graticulePath = SegmentPath()
    private val coastPath = SegmentPath()
    private val borderPath = SegmentPath()
    private val landPath = Path()
    private val invertedLandPath = Path()

    private val cellFillPath = Path()
    private val cellStrokePath = SegmentPath()

    /**
     * Skia's edge rasterizer loses precision with path coordinates beyond ~32767px, which
     * happens at high globe zoom, so all geometry is clipped to an expanded viewport first.
     */
    fun beginFrame(width: Float, height: Float) {
        clip.set(-width, -height, width * 2f, height * 2f)
    }

    fun DrawScope.drawGraticule(
        projector: GlobeMath.PreciseProjector,
        cx: Float,
        cy: Float,
        r: Float,
        color: Color
    ) {
        graticulePath.reset()
        for (line in GRATICULE) {
            val n = line.size / 2
            ensureProjected(n)
            var anyFront = false
            for (i in 0 until n) {
                projector.project(line[i * 2], line[i * 2 + 1], projected, i * 3)
                if (projected[i * 3 + 2] > FRONT_COS) anyFront = true
            }
            if (anyFront) {
                graticulePath.addProjectedLine(projected, n, closed = false, cx, cy, r, clip)
            }
        }
        drawPath(graticulePath.path, color, style = Stroke(width = 1f))
    }

    fun DrawScope.drawLand(
        land: List<LandData.Ring>,
        projector: GlobeMath.PreparedProjector,
        cx: Float,
        cy: Float,
        r: Float,
        centerLat: Double,
        centerLon: Double,
        fill: Color,
        coastline: Color,
        coastlineWidth: Float
    ) {
        landPath.rewind()
        coastPath.reset()
        probes.invalidate()
        for (ring in land) {
            val n = ring.size
            if (n < 3) continue
            ensureProjected(n)
            var anyFront = false
            var anyBack = false
            for (i in 0 until n) {
                projector.project(ring.projectionTerms, i * 4, projected, i * 3)
                val cosC = projected[i * 3 + 2]
                if (cosC > FRONT_COS) anyFront = true
                if (cosC < 0f) anyBack = true
            }
            if (!anyFront) continue

            buildFillPolygon(projected, n, cx, cy, r, polygon)
            // Fills of every landmass go into one path wound the same way, so they union into a
            // single draw. The rare ring whose horizon closure needs flipping is drawn alone.
            val invert = anyBack && projectedFillNeedsInversion(
                polygon, ring, cx, cy, r, probes.at(centerLat, centerLon)
            )
            val clipped = clipPolygon(polygon, clip, clipBufferA, clipBufferB)
            if (clipped.size >= 3) {
                if (invert) {
                    invertedLandPath.rewind()
                    invertedLandPath.fillType = PathFillType.EvenOdd
                    invertedLandPath.addOval(Rect(cx - r, cy - r, cx + r, cy + r))
                    invertedLandPath.addPolygon(clipped, counterClockwise = null)
                    drawPath(invertedLandPath, fill)
                } else {
                    landPath.addPolygon(clipped, counterClockwise = true)
                }
            }
            coastPath.addProjectedLine(projected, n, closed = true, cx, cy, r, clip)
        }
        drawPath(landPath, fill)
        // Coastlines go on after every fill, so a continent can never cover an island's outline.
        drawPath(coastPath.path, coastline, style = Stroke(width = coastlineWidth))
    }

    fun DrawScope.drawBorders(
        borders: List<LandData.Ring>,
        projector: GlobeMath.PreparedProjector,
        cx: Float,
        cy: Float,
        r: Float,
        color: Color,
        width: Float
    ) {
        borderPath.reset()
        for (line in borders) {
            val n = line.size
            if (n < 2) continue
            ensureProjected(n)
            var anyFront = false
            for (i in 0 until n) {
                projector.project(line.projectionTerms, i * 4, projected, i * 3)
                if (projected[i * 3 + 2] > FRONT_COS) anyFront = true
            }
            if (anyFront) borderPath.addProjectedLine(projected, n, closed = false, cx, cy, r, clip)
        }
        drawPath(borderPath.path, color, style = Stroke(width = width))
    }

    /**
     * The selected cell and its neighbors, and those still fading out; the selection is drawn last
     * so it stays on top.
     */
    fun DrawScope.drawGeohashGrid(
        cells: List<GlobeCell>,
        projector: GlobeMath.PreciseProjector,
        cx: Float,
        cy: Float,
        r: Float,
        accent: Color,
        grid: Color
    ) {
        // Those that are fully there share one path, so a border between two is not drawn twice.
        beginCells()
        for (index in cells.indices) {
            if (cells[index].neighborFrame == 1f) addCell(cells[index].bounds, projector, cx, cy, r)
        }
        drawNeighborCells(grid, 1f)
        for (index in cells.indices) {
            val alpha = cells[index].neighborFrame
            if (alpha <= 0f || alpha >= 1f) continue
            beginCells()
            addCell(cells[index].bounds, projector, cx, cy, r)
            drawNeighborCells(grid, alpha)
        }
        for (index in cells.indices) {
            val alpha = cells[index].selectedFrame
            if (alpha <= 0f) continue
            beginCells()
            addCell(cells[index].bounds, projector, cx, cy, r)
            drawPath(cellFillPath, accent.copy(alpha = 0.20f * alpha))
            drawPath(cellStrokePath.path, accent.copy(alpha = 0.35f * alpha), style = SelectedGlow)
            drawPath(cellStrokePath.path, accent.copy(alpha = accent.alpha * alpha), style = SelectedFrame)
        }
    }

    private fun beginCells() {
        cellFillPath.rewind()
        cellStrokePath.reset()
    }

    private fun DrawScope.drawNeighborCells(grid: Color, alpha: Float) {
        drawPath(cellFillPath, grid.copy(alpha = 0.05f * alpha))
        drawPath(cellStrokePath.path, grid.copy(alpha = grid.alpha * alpha), style = NeighborFrame)
    }

    private fun addCell(
        b: Geohash.Bounds,
        projector: GlobeMath.PreciseProjector,
        cx: Float,
        cy: Float,
        r: Float
    ) {
        val spanLat = b.latMax - b.latMin
        val spanLon = b.lonMax - b.lonMin
        val steps = ceil(spanLat / 1.5).toInt().coerceIn(4, 48)
        val n = steps * 4
        ensureProjected(n)

        // Sample the boundary without repeating corners: N edge west to east, E edge north to
        // south, S edge east to west, W edge south to north.
        var count = 0
        var anyFront = false
        fun add(lat: Double, lon: Double) {
            projector.project(lat, lon, projected, count * 3)
            if (projected[count * 3 + 2] > FRONT_COS) anyFront = true
            count++
        }
        for (s in 0 until steps) add(b.latMax, b.lonMin + spanLon * s / steps)
        for (s in 0 until steps) add(b.latMax - spanLat * s / steps, b.lonMax)
        for (s in 0 until steps) add(b.latMin, b.lonMax - spanLon * s / steps)
        for (s in 0 until steps) add(b.latMin + spanLat * s / steps, b.lonMin)
        if (!anyFront) return

        buildFillPolygon(projected, count, cx, cy, r, polygon)
        val clipped = clipPolygon(polygon, clip, clipBufferA, clipBufferB)
        if (clipped.size >= 3) cellFillPath.addPolygon(clipped, counterClockwise = true)
        cellStrokePath.addProjectedLine(projected, count, closed = true, cx, cy, r, clip)
    }

    private fun ensureProjected(points: Int) {
        if (projected.size < points * 3) projected = FloatArray(points * 3)
    }
}

private val NeighborFrame = Stroke(width = 1.6f)
private val SelectedGlow = Stroke(width = 7f)
private val SelectedFrame = Stroke(width = 3.2f)

/** A point counts as on the near side once it has turned this far toward the viewer. */
internal const val FRONT_COS = 0.005f

private const val GRATICULE_SPACING_DEGREES = 15
private const val GRATICULE_STEP_DEGREES = 4

/** Graticule polylines as flat (lat, lon) degree pairs: parallels to ±75°, then meridians. */
private val GRATICULE: List<DoubleArray> = buildList {
    for (lat in -75..75 step GRATICULE_SPACING_DEGREES) {
        val lons = (-180..180 step GRATICULE_STEP_DEGREES).toList()
        add(DoubleArray(lons.size * 2) { if (it % 2 == 0) lat.toDouble() else lons[it / 2].toDouble() })
    }
    for (lon in -180 until 180 step GRATICULE_SPACING_DEGREES) {
        val lats = (-90..90 step GRATICULE_STEP_DEGREES).toList()
        add(DoubleArray(lats.size * 2) { if (it % 2 == 0) lats[it / 2].toDouble() else lon.toDouble() })
    }
}
