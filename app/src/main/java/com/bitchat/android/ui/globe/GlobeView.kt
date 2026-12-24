package com.bitchat.android.ui.globe

import androidx.compose.ui.geometry.Size
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import com.bitchat.android.geohash.Geohash
import com.bitchat.android.nostr.GeohashChannelActivity
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlin.math.min

/**
 * Color palette for the globe, derived from the app theme by the caller.
 *
 * [shade] and [shadeStrength] set the sphere's limb darkening and night side: a full black shade
 * reads as depth on charcoal, but on warm paper the same shading turns muddy, so the day variant
 * uses a faint ink shade instead. [atmosphereStrength] scales the halo around the sphere the
 * same way.
 */
data class GlobeColors(
    val accent: Color,
    val land: Color,
    val coastline: Color,
    val border: Color,
    val oceanCenter: Color,
    val oceanEdge: Color,
    val atmosphere: Color,
    val graticule: Color,
    val grid: Color,
    val label: Color,
    val labelHalo: Color,
    val star: Color,
    val shade: Color = Color.Black,
    val shadeStrength: Float = 1f,
    val atmosphereStrength: Float = 1f
)

private class Star(val x: Float, val y: Float, val radius: Float, val alpha: Float)

/**
 * The globe's gradients depend only on where the globe sits and how large it is, so they are
 * rebuilt when it zooms, not on every frame of a drag.
 */
private class GlobeShading {
    private var cx = Float.NaN
    private var cy = Float.NaN
    private var r = Float.NaN
    private var colors: GlobeColors? = null

    lateinit var atmosphere: Brush
        private set
    lateinit var ocean: Brush
        private set
    lateinit var limb: Brush
        private set
    lateinit var night: Brush
        private set

    fun update(cx: Float, cy: Float, r: Float, colors: GlobeColors) {
        if (cx == this.cx && cy == this.cy && r == this.r && colors == this.colors) return
        this.cx = cx
        this.cy = cy
        this.r = r
        this.colors = colors
        val glow = colors.atmosphereStrength
        atmosphere = Brush.radialGradient(
            0f to colors.atmosphere.copy(alpha = 0.30f * glow),
            0.75f to colors.atmosphere.copy(alpha = 0.12f * glow),
            1f to Color.Transparent,
            center = Offset(cx, cy),
            radius = r * ATMOSPHERE_SCALE
        )
        ocean = Brush.radialGradient(
            0f to colors.oceanCenter,
            0.7f to colors.oceanCenter,
            1f to colors.oceanEdge,
            center = Offset(cx - r * 0.32f, cy - r * 0.38f),
            radius = r * 1.5f
        )
        val shade = colors.shade
        val strength = colors.shadeStrength
        limb = Brush.radialGradient(
            0f to Color.Transparent,
            0.62f to Color.Transparent,
            0.88f to shade.copy(alpha = 0.34f * strength),
            1f to shade.copy(alpha = 0.72f * strength),
            center = Offset(cx - r * 0.25f, cy - r * 0.3f),
            radius = r * 1.35f
        )
        night = Brush.linearGradient(
            0f to Color.Transparent,
            0.55f to Color.Transparent,
            1f to shade.copy(alpha = 0.42f * strength),
            start = Offset(cx - r * 0.7f, cy - r * 0.7f),
            end = Offset(cx + r * 0.75f, cy + r * 0.8f)
        )
    }
}

/**
 * The interactive globe. It draws the same full detail whether it is moving or at rest, so
 * labels, borders and coastlines never drop out mid-drag.
 *
 * Each canvas below sits in its own graphics layer. Without one, Compose records every sibling
 * canvas into the parent's layer, so the always-running crosshair pulse re-drew the whole globe
 * on every frame even when nothing moved.
 */
@Composable
fun GlobeView(
    state: GlobeState,
    colors: GlobeColors,
    land: List<LandData.Ring>,
    borders: List<LandData.Ring>,
    cities: List<LandData.City>,
    labelTypeface: Typeface?,
    labelTypefaceBold: Typeface?,
    modifier: Modifier = Modifier,
    activity: List<GeohashChannelActivity> = emptyList(),
    activityColors: GlobeActivityColors? = null,
    onMarkerTap: ((GlobeMarker) -> Unit)? = null,
    onBackgroundTap: (() -> Unit)? = null,
    /**
     * Where floating controls sit over the globe, in root coordinates. City names stay out of
     * them, so a name is never half hidden under a button.
     */
    obstacles: Collection<Rect> = emptyList()
) {
    val view = LocalView.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val labelPlacer = remember { LabelPlacer() }
    val density = LocalDensity.current

    val stars = remember {
        val rnd = kotlin.random.Random(42)
        List(160) {
            Star(
                x = rnd.nextFloat(),
                y = rnd.nextFloat(),
                radius = 0.6f + rnd.nextFloat() * 1.5f,
                alpha = 0.15f + rnd.nextFloat() * 0.55f
            )
        }
    }

    val renderer = remember { GlobeRenderer() }
    val shading = remember { GlobeShading() }

    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    }
    val haloPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            style = Paint.Style.STROKE
        }
    }

    val markerLayout = remember { GlobeMarkerLayout() }
    val markerAnimator = remember {
        val scale = android.provider.Settings.Global.getFloat(
            view.context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
        GlobeMarkerAnimator(durationScale = scale)
    }
    val markerTextPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val markerPulse by rememberInfiniteTransition(label = "markers").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800), RepeatMode.Restart),
        label = "markerPulse"
    )
    // The names keep clear of the circles, so both layers lay them out alike.
    fun markersFor(size: Size): List<GlobeMarker> =
        if (activityColors == null || state.baseRadiusPx <= 0f || activity.isEmpty()) {
            emptyList()
        } else {
            layoutGlobeMarkers(
                channels = activity,
                projector = GlobeMath.PreparedProjector(state.centerLat, state.centerLon),
                cx = size.width / 2f,
                cy = size.height / 2f,
                r = state.globeRadiusPx,
                width = size.width,
                height = size.height,
                density = density.density
            )
        }
    val currentOnMarkerTap by rememberUpdatedState(onMarkerTap)
    val currentOnBackgroundTap by rememberUpdatedState(onBackgroundTap)

    val pulse by rememberInfiniteTransition(label = "crosshair").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "crosshairAlpha"
    )

    LaunchedEffect(state) {
        // Fire intro once the viewport size is known.
        snapshotFlow { state.baseRadiusPx }.first { it > 0f }
        state.playPendingIntroIfAny()
    }

    LaunchedEffect(state) {
        snapshotFlow { state.selectedGeohash }
            .drop(1)
            .collect {
                // Tick for cells the user drags across, not for every cell a fly-in passes.
                if (state.isAnimating) return@collect
                @Suppress("DEPRECATION")
                view.performHapticFeedback(
                    HapticFeedbackConstants.KEYBOARD_TAP,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                )
            }
    }

    val labelTextSize = with(density) { 12.5.sp.toPx() }
    val labelTextSizeSmall = with(density) { 10.sp.toPx() }

    Box(modifier = modifier.onGloballyPositioned { origin = it.positionInRoot() }) {
        // Static background: its layer is recorded once and only replayed afterwards.
        Canvas(modifier = Modifier.matchParentSize().graphicsLayer()) {
            stars.forEach { star ->
                drawCircle(
                    color = colors.star.copy(alpha = colors.star.alpha * star.alpha),
                    radius = star.radius * density.density,
                    center = Offset(star.x * size.width, star.y * size.height)
                )
            }
        }

        Canvas(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer()
                .onSizeChanged { size: IntSize ->
                    val minDim = min(size.width, size.height).toFloat()
                    state.setViewport(minDim * 0.44f, minDim)
                }
            .pointerInput(state) {
                var lastTapTime = 0L
                var lastTapPos = Offset.Zero
                awaitEachGesture {
                    val down = awaitFirstDown()
                    state.cancelAnimations()
                    state.isInteracting = true
                    val downTime = SystemClock.uptimeMillis()
                    val downPos = down.position
                    var moved = Offset.Zero
                    var dragStarted = false
                    var hadMultiplePointers = false
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size > 1) {
                            hadMultiplePointers = true
                            velocityTracker.resetTracking()
                        }

                        val pan = event.calculatePan()
                        val zoomChange = event.calculateZoom()

                        if (pan != Offset.Zero) {
                            moved += pan
                            if (!dragStarted && moved.getDistance() >= viewConfiguration.touchSlop) {
                                dragStarted = true
                            }
                            if (dragStarted) state.rotateBy(pan.x, pan.y)
                        }
                        if (zoomChange != 1f) {
                            state.zoomBy(zoomChange)
                        }
                        if (!hadMultiplePointers && pressed.size == 1) {
                            val change = pressed[0]
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                        }
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }

                    state.isInteracting = false
                    val upTime = SystemClock.uptimeMillis()
                    val isTap = !hadMultiplePointers &&
                        !dragStarted &&
                        upTime - downTime < 400 &&
                        moved.getDistance() < viewConfiguration.touchSlop

                    val tappedMarker = if (isTap) {
                        currentOnMarkerTap?.let {
                            markerLayout.hitTest(downPos, MARKER_TAP_SLOP_DP * density.density)
                        }
                    } else null
                    if (tappedMarker != null) {
                        lastTapTime = 0L
                        currentOnMarkerTap?.invoke(tappedMarker)
                    } else if (isTap) {
                        currentOnBackgroundTap?.invoke()
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val r = state.globeRadiusPx
                        if (r > 0f) {
                            val latLon = GlobeMath.unproject(
                                ((downPos.x - cx) / r).toDouble(),
                                ((downPos.y - cy) / r).toDouble(),
                                state.centerLat,
                                state.centerLon
                            )
                            if (latLon != null) {
                                val now = upTime
                                val lastTap = lastTapTime
                                val isDouble = now - lastTap < 350 &&
                                    (downPos - lastTapPos).getDistance() < viewConfiguration.touchSlop * 4
                                lastTapTime = now
                                lastTapPos = downPos
                                if (isDouble) {
                                    val targetZoom = (state.zoom * 1.9f).coerceAtMost(GlobeMath.MAX_ZOOM)
                                    state.animateTo(latLon.first, latLon.second, targetZoom, null, 500)
                                } else {
                                    state.animateTo(latLon.first, latLon.second, null, null, 450)
                                }
                            }
                        }
                    } else if (dragStarted && !hadMultiplePointers) {
                        val velocity = velocityTracker.calculateVelocity()
                        state.fling(velocity.x, velocity.y)
                    }
                }
            }
        ) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            if (state.baseRadiusPx <= 0f) return@Canvas
            val r = state.globeRadiusPx
            val cLat = state.centerLat
            val cLon = state.centerLon
            val center = Offset(cx, cy)
            val projector = GlobeMath.PreparedProjector(cLat, cLon)
            val preciseProjector = GlobeMath.PreciseProjector(cLat, cLon)

            shading.update(cx, cy, r, colors)
            drawCircle(brush = shading.atmosphere, radius = r * ATMOSPHERE_SCALE, center = center)
            drawCircle(brush = shading.ocean, radius = r, center = center)

            with(renderer) {
                beginFrame(size.width, size.height)
                drawGraticule(preciseProjector, cx, cy, r, colors.graticule)
                drawLand(
                    land = land,
                    projector = projector,
                    cx = cx,
                    cy = cy,
                    r = r,
                    centerLat = cLat,
                    centerLon = cLon,
                    fill = colors.land,
                    coastline = colors.coastline,
                    coastlineWidth = COASTLINE_WIDTH_PX
                )
                drawBorders(borders, projector, cx, cy, r, colors.border, BORDER_WIDTH_PX)
            }

            // Sphere shading: dark limb + night side for 3D depth
            drawCircle(brush = shading.limb, radius = r + 1, center = center)
            drawCircle(brush = shading.night, radius = r + 1, center = center)

            val selected = state.selectedGeohash
            if (selected.isNotEmpty()) {
                with(renderer) {
                    drawGeohashGrid(selected, preciseProjector, cx, cy, r, colors.accent, colors.grid)
                }
            }

            // Everything a name must not touch goes first: the controls, the activity circles,
            // the crosshair and the selected cell's frame.
            labelPlacer.reset(obstacles, origin, padding = LABEL_GAP_DP * density.density)
            markersFor(size).forEach {
                val reach = it.radius + LABEL_GAP_DP * density.density
                labelPlacer.block(it.x - reach, it.y - reach, it.x + reach, it.y + reach)
            }
            val crosshair = CROSSHAIR_REACH_DP * density.density
            labelPlacer.block(cx - crosshair, cy - crosshair, cx + crosshair, cy + crosshair)
            if (selected.isNotEmpty()) {
                labelPlacer.blockFrame(selected, cx, cy, r, cLat, cLon)
                drawGeohashLabels(
                    state, cx, cy, r, cLat, cLon, colors,
                    labelPaint, haloPaint, labelTypeface, labelTypefaceBold,
                    labelTextSize, labelTextSizeSmall,
                    includeNeighbors = true,
                    labels = labelPlacer,
                    belowCrosshair = crosshair
                )
            }
            drawCities(
                cities, state, projector, cx, cy, r, colors,
                labelPaint, haloPaint, labelTypeface, labelTextSizeSmall, density.density,
                labelPlacer
            )
        }

        // The crosshair pulses forever; its own layer keeps that from re-drawing the globe.
        Canvas(modifier = Modifier.matchParentSize().graphicsLayer()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val crossAlpha = if (state.isInMotion) 0.9f else pulse
            val crossColor = colors.accent.copy(alpha = crossAlpha)
            val gap = CROSSHAIR_GAP_DP * density.density
            val len = (CROSSHAIR_REACH_DP - CROSSHAIR_GAP_DP) * density.density
            val strokeW = 1.6f * density.density
            drawLine(crossColor, Offset(cx - gap - len, cy), Offset(cx - gap, cy), strokeW)
            drawLine(crossColor, Offset(cx + gap, cy), Offset(cx + gap + len, cy), strokeW)
            drawLine(crossColor, Offset(cx, cy - gap - len), Offset(cx, cy - gap), strokeW)
            drawLine(crossColor, Offset(cx, cy + gap), Offset(cx, cy + gap + len), strokeW)
            drawCircle(crossColor, radius = 1.8f * density.density, center = Offset(cx, cy))
        }
        // Activity markers get their own layer, above the crosshair so a centered marker's
        // count stays readable; their pulse never redraws the globe geometry.
        if (activityColors != null) {
            Canvas(modifier = Modifier.matchParentSize().graphicsLayer()) {
                val markers = markersFor(size)
                markerLayout.markers = markers
                val frames = markerAnimator.frame(markers, System.nanoTime())
                val nowSeconds = System.currentTimeMillis() / 1000
                // Read the animation clock only while something moves: entering, leaving or
                // pulsing markers. A settled, quiet globe then stops redrawing this layer.
                val anyRecent = markers.any {
                    it.messages > 0 && nowSeconds - it.lastActiveAt < MARKER_RECENT_SECONDS
                }
                val pulsePhase = if (anyRecent || markerAnimator.isAnimating) markerPulse else 0f
                drawGlobeMarkers(
                    frames = frames,
                    colors = activityColors,
                    selectedGeohash = state.selectedGeohash,
                    pulsePhase = if (anyRecent) pulsePhase else 0f,
                    nowSeconds = nowSeconds,
                    textPaint = markerTextPaint,
                    typeface = labelTypefaceBold ?: labelTypeface,
                    density = density.density
                )
            }
        }
    }
}

private const val MARKER_TAP_SLOP_DP = 12f
private const val ATMOSPHERE_SCALE = 1.22f
private const val COASTLINE_WIDTH_PX = 1.4f
private const val BORDER_WIDTH_PX = 1.2f
/** Clear space around every name on the map. */
private const val LABEL_GAP_DP = 3f
private const val CROSSHAIR_GAP_DP = 5f
/** From the crosshair's centre to the tips of its arms. */
private const val CROSSHAIR_REACH_DP = 14f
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
private fun LabelPlacer.blockFrame(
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

private fun DrawScope.drawCities(
    cities: List<LandData.City>,
    state: GlobeState,
    projector: GlobeMath.PreparedProjector,
    cx: Float, cy: Float, r: Float,
    colors: GlobeColors,
    labelPaint: Paint,
    haloPaint: Paint,
    typeface: Typeface?,
    textSize: Float,
    density: Float,
    labels: LabelPlacer
) {
    if (cities.isEmpty()) return
    val projection = FloatArray(3)
    val zoom = state.zoom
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
        projector.project(city.projectionTerms, 0, projection, 0)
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
            dots[index] = 1 + labels.block(sx - dotRadius, sy - dotRadius, sx + dotRadius, sy + dotRadius)
        }
    }
    if (!named) return

    val canvas = drawContext.canvas.nativeCanvas
    for (paint in arrayOf(labelPaint, haloPaint)) {
        paint.textSize = textSize
        paint.typeface = typeface
        paint.textAlign = Paint.Align.LEFT
    }
    haloPaint.strokeWidth = textSize * 0.16f
    val rise = labelPaint.ascent()
    val drop = labelPaint.descent()
    // Cities come most important first, so a name with no room is the one left out.
    for ((index, city) in cities.withIndex()) {
        if (dots[index] == 0) continue
        val important = city.capital || city.megacity
        if (!important && zoom < 6f) continue
        projector.project(city.projectionTerms, 0, projection, 0)
        val alpha = projection[2].coerceIn(0.25f, 1f)
        val sx = cx + projection[0] * r
        val sy = cy + projection[1] * r
        val beside = (if (important) 2.6f else 1.8f) * density + 4 * density
        val ty = sy - (drop + rise) / 2f
        val width = labelPaint.measureText(city.name)
        fun fits(tx: Float) = tx >= 0f && tx + width <= size.width &&
            labels.claim(tx, ty + rise, tx + width, ty + drop, own = dots[index] - 1)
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

private fun DrawScope.drawGeohashLabels(
    state: GlobeState,
    cx: Float, cy: Float, r: Float,
    cLat: Double, cLon: Double,
    colors: GlobeColors,
    labelPaint: Paint,
    haloPaint: Paint,
    labelTypeface: Typeface?,
    labelTypefaceBold: Typeface?,
    selectedSize: Float,
    neighborSize: Float,
    includeNeighbors: Boolean,
    labels: LabelPlacer,
    /** Distance from the centre at which a name clears the crosshair. */
    belowCrosshair: Float
) {
    val selected = state.selectedGeohash
    val cells = linkedSetOf(selected)
    if (includeNeighbors) cells.addAll(Geohash.neighborsSamePrecision(selected))
    val canvas = drawContext.canvas.nativeCanvas

    for (cell in cells) {
        val isSelected = cell == selected
        val (lat, lon) = Geohash.decodeToCenter(cell)
        val p = GlobeMath.project(lat, lon, cLat, cLon) ?: continue
        if (p.cosC < 0.08f) continue
        val sx = cx + p.x * r
        val sy = cy + p.y * r
        val paint = labelPaint
        paint.textSize = if (isSelected) selectedSize else neighborSize
        paint.typeface = if (isSelected) (labelTypefaceBold ?: labelTypeface) else labelTypeface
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
            labels.claim(sx - halfWidth, y - halfHeight, sx + halfWidth, y + halfHeight)
        // In the middle of its cell; the selected one also under or over the crosshair.
        val clear = belowCrosshair + halfHeight + LABEL_GAP_DP * 2 * density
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
