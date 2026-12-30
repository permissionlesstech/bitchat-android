package com.bitchat.android.ui.globe

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp

/** The type names are set in. Only the selected cell's is bold and large. */
internal class GlobeLabelStyle(val typeface: Typeface?, val typefaceBold: Typeface?, density: Density) {
    val selectedSize = with(density) { 12.5.sp.toPx() }
    val size = with(density) { 10.sp.toPx() }
}

/** Writes the names of cells and cities on the globe, each only where it covers nothing else. */
internal class GlobeLabelPainter {
    private val placer = LabelPlacer()
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
    }

    /**
     * Everything a name must not touch goes first: the controls, the activity circles, the
     * crosshair and the selected cell's frame.
     */
    fun DrawScope.beginFrame(
        frame: GlobeFrame,
        selected: GlobeCell?,
        obstacles: Collection<Rect>,
        origin: Offset,
        markers: List<GlobeMarker>
    ) {
        val cx = frame.cx
        val cy = frame.cy
        placer.reset(obstacles, origin, padding = LABEL_GAP_DP * density)
        markers.forEach {
            val reach = it.radius + LABEL_GAP_DP * density
            placer.block(it.x - reach, it.y - reach, it.x + reach, it.y + reach)
        }
        val crosshair = CROSSHAIR_REACH_DP * density
        placer.block(cx - crosshair, cy - crosshair, cx + crosshair, cy + crosshair)
        selected?.let { placer.blockFrame(it.bounds, frame.preciseProjector, cx, cy, frame.r) }
    }

    /** The names of the selected cell and of those around it, and of the ones on their way out. */
    fun DrawScope.drawGeohashLabels(
        frame: GlobeFrame,
        animator: GlobeMapAnimator,
        colors: GlobeColors,
        style: GlobeLabelStyle
    ) {
        val cells = animator.cells
        val projection = placer.projected
        val tolerance = LABEL_TOLERANCE_DP * density

        // The selected cell first: its name has the first claim on the room. Those selected before
        // claim none, so they may go after it.
        setUpText(labelPaint, style.selectedSize, style.typefaceBold ?: style.typeface, Paint.Align.CENTER)
        animator.selectedCell?.let { drawSelectedName(it, frame, animator, colors, tolerance) }
        for (index in cells.indices) {
            val cell = cells[index]
            if (cell.isSelected || cell.name <= 0f) continue
            drawSelectedName(cell, frame, animator, colors, tolerance)
        }

        setUpText(labelPaint, style.size, style.typeface, Paint.Align.CENTER)
        setUpText(haloPaint, style.size, style.typeface, Paint.Align.CENTER)
        haloPaint.strokeWidth = style.size * 0.18f
        val halfHeight = (labelPaint.descent() - labelPaint.ascent()) / 2f
        val toBaseline = (labelPaint.descent() + labelPaint.ascent()) / 2f
        for (index in cells.indices) {
            val cell = cells[index]
            if (!cell.isNeighbor && cell.smallName <= 0f) continue
            frame.preciseProjector.project(cell.latitude, cell.longitude, projection, 0)
            val depth = projection[2]
            if (depth <= 0f) {
                cell.smallName = 0f
                continue
            }
            if (cell.smallNameWidth.isNaN()) cell.smallNameWidth = labelPaint.measureText(cell.geohash)
            val x = frame.cx + projection[0] * frame.r
            val y = frame.cy + projection[1] * frame.r
            animator.placeSmallName(cell, placer, x, y, cell.smallNameWidth / 2f, halfHeight, tolerance)
            if (cell.smallName <= 0f) continue
            val alpha = cell.smallName * limbFade(depth)
            labelPaint.color = argb(160 * depth.coerceIn(0.4f, 1f) * alpha, colors.label)
            haloPaint.color = argb(120 * alpha, colors.labelHalo)
            drawContext.canvas.nativeCanvas.drawText(cell.geohash, x, y - toBaseline, haloPaint)
            drawContext.canvas.nativeCanvas.drawText(cell.geohash, x, y - toBaseline, labelPaint)
        }
    }

    /**
     * The name of the selected cell, or of one that was until a moment ago, in the type that
     * [labelPaint] is set up for.
     */
    private fun DrawScope.drawSelectedName(
        cell: GlobeCell,
        frame: GlobeFrame,
        animator: GlobeMapAnimator,
        colors: GlobeColors,
        tolerance: Float
    ) {
        val cy = frame.cy
        val paint = labelPaint
        val projection = placer.projected
        frame.preciseProjector.project(cell.latitude, cell.longitude, projection, 0)
        val depth = projection[2]
        if (depth <= 0f) {
            cell.name = 0f
            return
        }
        if (cell.nameWidth.isNaN()) cell.nameWidth = paint.measureText(cell.geohash)
        val halfHeight = (paint.descent() - paint.ascent()) / 2f
        // Distance from the centre at which a name clears the crosshair.
        val clear = CROSSHAIR_REACH_DP * density + halfHeight + LABEL_GAP_DP * 2 * density
        val x = frame.cx + projection[0] * frame.r
        val y = animator.placeName(
            cell, placer, x, cell.nameWidth / 2f, halfHeight,
            middle = cy + projection[1] * frame.r,
            below = cy + clear,
            above = cy - clear,
            tolerance = tolerance
        )
        if (cell.name <= 0f) return
        val alpha = cell.name * limbFade(depth)
        setUpText(haloPaint, paint.textSize, paint.typeface, Paint.Align.CENTER)
        haloPaint.strokeWidth = paint.textSize * 0.18f
        paint.color = argb(255 * alpha, colors.accent)
        haloPaint.color = argb(200 * alpha, colors.labelHalo)
        val baseline = y - (paint.descent() + paint.ascent()) / 2f
        drawContext.canvas.nativeCanvas.drawText(cell.geohash, x, baseline, haloPaint)
        drawContext.canvas.nativeCanvas.drawText(cell.geohash, x, baseline, paint)
    }

    fun DrawScope.drawCities(
        frame: GlobeFrame,
        cities: List<LandData.City>,
        animator: GlobeMapAnimator,
        zoom: Float,
        colors: GlobeColors,
        style: GlobeLabelStyle
    ) {
        val tracks = animator.updateCities(cities)
        if (cities.isEmpty()) return
        val projection = placer.projected
        // Every dot first, so that a name keeps clear of its neighbours' dots too.
        val named = zoom >= NAMES_FROM_ZOOM || tracks.hasNames
        for (index in cities.indices) {
            val city = cities[index]
            tracks.dot[index] = OFF_SCREEN
            val rankAlpha = cityRankAlpha(city.rank, zoom)
            val isNamed = tracks.isNamed(index)
            if (rankAlpha <= 0f && !isNamed) continue
            frame.projector.project(city.projectionTerms, 0, projection, 0)
            val sx = frame.cx + projection[0] * frame.r
            val sy = frame.cy + projection[1] * frame.r
            // As far out as its name reaches back in.
            val reach = 50f + if (isNamed) tracks.nameWidth[index] else 0f
            if (projection[2] <= 0f || sx < -reach || sx > size.width + reach || sy < -50f || sy > size.height + 50f) {
                tracks.hideName(index)
                continue
            }
            tracks.x[index] = sx
            tracks.y[index] = sy
            tracks.depth[index] = projection[2]
            tracks.dot[index] = NO_DOT
            if (rankAlpha <= 0f) continue

            val alpha = cityAlpha(projection[2]) * rankAlpha * tracks.dots
            val dotRadius = cityDotRadius(city) * density
            val dotColor = if (city.capital) colors.accent.copy(alpha = alpha)
                else colors.label.copy(alpha = alpha * 0.85f)
            drawCircle(dotColor, radius = dotRadius, center = Offset(sx, sy))

            if (named) {
                tracks.dot[index] = placer.block(sx - dotRadius, sy - dotRadius, sx + dotRadius, sy + dotRadius)
            }
        }
        tracks.hasNames = false
        if (!named) return

        val canvas = drawContext.canvas.nativeCanvas
        setUpText(labelPaint, style.size, style.typeface, Paint.Align.LEFT)
        setUpText(haloPaint, style.size, style.typeface, Paint.Align.LEFT)
        haloPaint.strokeWidth = style.size * 0.16f
        val rise = labelPaint.ascent()
        val drop = labelPaint.descent()
        // Cities come most important first, so a name with no room is the one left out.
        for (index in cities.indices) {
            if (tracks.dot[index] == OFF_SCREEN) continue
            val city = cities[index]
            val isWanted = tracks.dot[index] != NO_DOT &&
                zoom >= if (city.capital || city.megacity) NAMES_FROM_ZOOM else ALL_NAMES_FROM_ZOOM
            if (!isWanted && !tracks.isNamed(index)) continue
            if (tracks.nameWidth[index].isNaN()) tracks.nameWidth[index] = labelPaint.measureText(city.name)
            val beside = (cityDotRadius(city) + 4f) * density
            val ty = tracks.y[index] - (drop + rise) / 2f
            animator.placeCityName(
                index, isWanted, placer,
                gap = beside,
                top = ty + rise,
                bottom = ty + drop,
                screenWidth = size.width,
                tolerance = LABEL_TOLERANCE_DP * density
            )
            val alpha = cityAlpha(tracks.depth[index])
            val right = tracks.right[index]
            val left = tracks.left[index]
            if (right > 0f) {
                labelPaint.color = argb(200 * alpha * right, colors.label)
                haloPaint.color = argb(140 * alpha * right, colors.labelHalo)
                canvas.drawText(city.name, tracks.x[index] + beside, ty, haloPaint)
                canvas.drawText(city.name, tracks.x[index] + beside, ty, labelPaint)
            }
            if (left > 0f) {
                val tx = tracks.x[index] - beside - tracks.nameWidth[index]
                labelPaint.color = argb(200 * alpha * left, colors.label)
                haloPaint.color = argb(140 * alpha * left, colors.labelHalo)
                canvas.drawText(city.name, tx, ty, haloPaint)
                canvas.drawText(city.name, tx, ty, labelPaint)
            }
            if (right > 0f || left > 0f) tracks.hasNames = true
        }
        labelPaint.textAlign = Paint.Align.CENTER
        haloPaint.textAlign = Paint.Align.CENTER
    }

    private companion object {
        /** Clear space around every name on the map. */
        const val LABEL_GAP_DP = 3f
        /** How much closer than [LABEL_GAP_DP] a name that is shown may come before it gives way. */
        const val LABEL_TOLERANCE_DP = 2f
        /** Names of capitals and megacities show from here on, */
        const val NAMES_FROM_ZOOM = 2.5f
        /** and those of every city from here. */
        const val ALL_NAMES_FROM_ZOOM = 6f
    }
}

private fun cityDotRadius(city: LandData.City): Float = if (city.capital || city.megacity) 2.6f else 1.8f

/** Fainter toward the edge of the globe, and gone where a city turns over it. */
private fun cityAlpha(depth: Float): Float = depth.coerceIn(0.25f, 1f) * limbFade(depth)

/** [color] with an [alpha] of 0 to 255. */
private fun argb(alpha: Float, color: Color): Int = android.graphics.Color.argb(
    alpha.toInt(),
    (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt()
)

private fun setUpText(paint: Paint, size: Float, typeface: Typeface?, align: Paint.Align) {
    paint.textSize = size
    paint.typeface = typeface
    paint.textAlign = align
}
