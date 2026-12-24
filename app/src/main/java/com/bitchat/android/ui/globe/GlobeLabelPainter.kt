package com.bitchat.android.ui.globe

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.bitchat.android.geohash.Geohash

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
        selected: String,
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
        if (selected.isNotEmpty()) {
            placer.blockFrame(selected, cx, cy, frame.r, frame.centerLat, frame.centerLon)
        }
    }

    /** The name of [selected] and of the cells around it. */
    fun DrawScope.drawGeohashLabels(
        frame: GlobeFrame,
        selected: String,
        colors: GlobeColors,
        style: GlobeLabelStyle
    ) {
        val cx = frame.cx
        val cy = frame.cy
        val r = frame.r
        val cells = linkedSetOf(selected)
        cells.addAll(Geohash.neighborsSamePrecision(selected))
        val canvas = drawContext.canvas.nativeCanvas

        for (cell in cells) {
            val isSelected = cell == selected
            val (lat, lon) = Geohash.decodeToCenter(cell)
            val p = GlobeMath.project(lat, lon, frame.centerLat, frame.centerLon) ?: continue
            if (p.cosC < 0.08f) continue
            val sx = cx + p.x * r
            val sy = cy + p.y * r
            val paint = labelPaint
            paint.textSize = if (isSelected) style.selectedSize else style.size
            paint.typeface = if (isSelected) (style.typefaceBold ?: style.typeface) else style.typeface
            paint.color = if (isSelected) {
                android.graphics.Color.argb(255, (colors.accent.red * 255).toInt(), (colors.accent.green * 255).toInt(), (colors.accent.blue * 255).toInt())
            } else {
                android.graphics.Color.argb(
                    (160 * p.cosC.coerceIn(0.4f, 1f)).toInt(),
                    (colors.label.red * 255).toInt(), (colors.label.green * 255).toInt(), (colors.label.blue * 255).toInt()
                )
            }
            val halfWidth = paint.measureText(cell) / 2f
            val halfHeight = (paint.descent() - paint.ascent()) / 2f
            fun fits(y: Float) =
                placer.claim(sx - halfWidth, y - halfHeight, sx + halfWidth, y + halfHeight)
            // In the middle of its cell; the selected one also under or over the crosshair.
            val clear = CROSSHAIR_REACH_DP * density + halfHeight + LABEL_GAP_DP * 2 * density
            val y = when {
                fits(sy) -> sy
                isSelected && fits(cy + clear) -> cy + clear
                isSelected && fits(cy - clear) -> cy - clear
                else -> continue
            }
            val baseline = y - ((paint.descent() + paint.ascent()) / 2f)
            haloPaint.textSize = paint.textSize
            haloPaint.typeface = paint.typeface
            haloPaint.strokeWidth = paint.textSize * 0.18f
            haloPaint.color = android.graphics.Color.argb(
                if (isSelected) 200 else 120,
                (colors.labelHalo.red * 255).toInt(), (colors.labelHalo.green * 255).toInt(), (colors.labelHalo.blue * 255).toInt()
            )
            canvas.drawText(cell, sx, baseline, haloPaint)
            canvas.drawText(cell, sx, baseline, paint)
        }
    }

    fun DrawScope.drawCities(
        frame: GlobeFrame,
        cities: List<LandData.City>,
        zoom: Float,
        colors: GlobeColors,
        style: GlobeLabelStyle
    ) {
        if (cities.isEmpty()) return
        val cx = frame.cx
        val cy = frame.cy
        val r = frame.r
        val projection = FloatArray(3)
        val maxRank = when {
            zoom < 2f -> 1
            zoom < 8f -> 3
            zoom < 40f -> 4
            else -> 10
        }
        // Every dot first, so that a name keeps clear of its neighbours' dots too.
        val named = zoom >= 2.5f
        val dots = IntArray(if (named) cities.size else 0)
        for ((index, city) in cities.withIndex()) {
            if (city.rank > maxRank) continue
            frame.projector.project(city.projectionTerms, 0, projection, 0)
            val cosC = projection[2]
            if (cosC < 0.03f) continue
            val sx = cx + projection[0] * r
            val sy = cy + projection[1] * r
            if (sx < -50 || sx > size.width + 50 || sy < -50 || sy > size.height + 50) continue

            val alpha = cosC.coerceIn(0.25f, 1f)
            val important = city.capital || city.megacity
            val dotRadius = (if (important) 2.6f else 1.8f) * density
            val dotColor = if (city.capital) colors.accent.copy(alpha = alpha)
                else colors.label.copy(alpha = alpha * 0.85f)
            drawCircle(dotColor, radius = dotRadius, center = Offset(sx, sy))

            if (named) {
                // 0 stands for a city that is not on screen.
                dots[index] = 1 + placer.block(sx - dotRadius, sy - dotRadius, sx + dotRadius, sy + dotRadius)
            }
        }
        if (!named) return

        val canvas = drawContext.canvas.nativeCanvas
        for (paint in arrayOf(labelPaint, haloPaint)) {
            paint.textSize = style.size
            paint.typeface = style.typeface
            paint.textAlign = Paint.Align.LEFT
        }
        haloPaint.strokeWidth = style.size * 0.16f
        val rise = labelPaint.ascent()
        val drop = labelPaint.descent()
        // Cities come most important first, so a name with no room is the one left out.
        for ((index, city) in cities.withIndex()) {
            if (dots[index] == 0) continue
            val important = city.capital || city.megacity
            if (!important && zoom < 6f) continue
            frame.projector.project(city.projectionTerms, 0, projection, 0)
            val alpha = projection[2].coerceIn(0.25f, 1f)
            val sx = cx + projection[0] * r
            val sy = cy + projection[1] * r
            val beside = (if (important) 2.6f else 1.8f) * density + 4 * density
            val ty = sy - (drop + rise) / 2f
            val width = labelPaint.measureText(city.name)
            fun fits(tx: Float) = tx >= 0f && tx + width <= size.width &&
                placer.claim(tx, ty + rise, tx + width, ty + drop, own = dots[index] - 1)
            // On the right of its dot, or on the left where the right is taken or off the screen.
            val tx = when {
                fits(sx + beside) -> sx + beside
                fits(sx - beside - width) -> sx - beside - width
                else -> continue
            }
            labelPaint.color = android.graphics.Color.argb(
                (200 * alpha).toInt(),
                (colors.label.red * 255).toInt(), (colors.label.green * 255).toInt(), (colors.label.blue * 255).toInt()
            )
            haloPaint.color = android.graphics.Color.argb(
                (140 * alpha).toInt(),
                (colors.labelHalo.red * 255).toInt(), (colors.labelHalo.green * 255).toInt(), (colors.labelHalo.blue * 255).toInt()
            )
            canvas.drawText(city.name, tx, ty, haloPaint)
            canvas.drawText(city.name, tx, ty, labelPaint)
        }
        labelPaint.textAlign = Paint.Align.CENTER
        haloPaint.textAlign = Paint.Align.CENTER
    }

    private companion object {
        /** Clear space around every name on the map. */
        const val LABEL_GAP_DP = 3f
    }
}
