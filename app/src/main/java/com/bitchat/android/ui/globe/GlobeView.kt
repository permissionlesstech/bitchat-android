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
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.runtime.State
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
import com.bitchat.android.ui.theme.BitchatMotion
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
    val animationScale = remember {
        android.provider.Settings.Global.getFloat(
            view.context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
    }
    val markerAnimator = remember { GlobeMarkerAnimator(durationScale = animationScale) }
    val mapAnimator = remember { GlobeMapAnimator(durationScale = animationScale) }
    val markerTextPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val markerPulse = rememberInfiniteTransition(label = "markers").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800), RepeatMode.Restart),
        label = "markerPulse"
    )
    // The borders are read after the land, which is on screen by then.
    val bordersAlpha by animateFloatAsState(
        targetValue = if (borders.isEmpty()) 0f else 1f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS),
        label = "borders"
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
                val border = colors.border.copy(alpha = colors.border.alpha * bordersAlpha)
                drawBorders(borders, projector, cx, cy, r, border, BORDER_WIDTH_PX)
            }

            // Sphere shading: dark limb + night side for 3D depth
            drawCircle(brush = shading.limb, radius = r + 1, center = center)
            drawCircle(brush = shading.night, radius = r + 1, center = center)

            mapAnimator.beginFrame(System.nanoTime())
            mapAnimator.updateCells(state.selectedGeohash)
            with(renderer) {
                drawGeohashGrid(mapAnimator.cells, preciseProjector, cx, cy, r, colors.accent, colors.grid)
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
            mapAnimator.selectedCell?.let { labelPlacer.blockFrame(it.bounds, preciseProjector, cx, cy, r) }
            drawGeohashLabels(
                mapAnimator, preciseProjector, cx, cy, r, colors,
                labelPaint, haloPaint, labelTypeface, labelTypefaceBold,
                labelTextSize, labelTextSizeSmall,
                labels = labelPlacer,
                belowCrosshair = crosshair
            )
            drawCities(
                cities, mapAnimator, state.zoom, projector, cx, cy, r, colors,
                labelPaint, haloPaint, labelTypeface, labelTextSizeSmall, density.density,
                labelPlacer
            )
            // Only while something is on its way: a settled map stops redrawing.
            if (mapAnimator.isAnimating) redrawWith(markerPulse)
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
                val nowSeconds = System.currentTimeMillis() / 1000
                val frames = markerAnimator.frame(
                    markers = markers,
                    nowNanos = System.nanoTime(),
                    selectedGeohash = state.selectedGeohash,
                    labelRadius = LABEL_MIN_RADIUS_DP * density.density,
                    nowSeconds = nowSeconds
                )
                // Read the animation clock only while something moves: entering, leaving or
                // pulsing markers. A settled, quiet globe then stops redrawing this layer.
                val anyRecent = markers.any {
                    it.messages > 0 && nowSeconds - it.lastActiveAt < MARKER_RECENT_SECONDS
                }
                val pulsePhase = if (anyRecent || markerAnimator.isAnimating) markerPulse.value else 0f
                drawGlobeMarkers(
                    frames = frames,
                    colors = activityColors,
                    pulsePhase = pulsePhase,
                    textPaint = markerTextPaint,
                    typeface = labelTypefaceBold ?: labelTypeface,
                    density = density.density
                )
            }
        }
    }
}

/** Has the canvas drawn again on the next frame, by reading a [clock] that never stands still. */
private fun redrawWith(clock: State<Float>): Float = clock.value

private const val MARKER_TAP_SLOP_DP = 12f
private const val ATMOSPHERE_SCALE = 1.22f
private const val COASTLINE_WIDTH_PX = 1.4f
private const val BORDER_WIDTH_PX = 1.2f
/** Clear space around every name on the map. */
private const val LABEL_GAP_DP = 3f
/** How much closer than [LABEL_GAP_DP] a name that is shown may come before it gives way. */
private const val LABEL_TOLERANCE_DP = 2f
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

    /** Room for one projected point, for whoever places labels. */
    val projected = FloatArray(3)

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
     * box the label may touch, such as the dot it names. [tolerance] is how much closer than the
     * padding others may be.
     */
    fun claim(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        own: Int = -1,
        tolerance: Float = 0f
    ): Boolean {
        val pad = pad - tolerance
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

/** Blocks the outline of a cell, piece by piece, so that no name is crossed by it. */
private fun LabelPlacer.blockFrame(
    bounds: Geohash.Bounds,
    projector: GlobeMath.PreciseProjector,
    cx: Float, cy: Float, r: Float
) {
    fun side(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double) {
        var lastX = Float.NaN
        var lastY = Float.NaN
        for (step in 0..FRAME_STEPS) {
            val t = step / FRAME_STEPS.toDouble()
            projector.project(fromLat + (toLat - fromLat) * t, fromLon + (toLon - fromLon) * t, projected, 0)
            if (projected[2] < 0.03f) {
                lastX = Float.NaN
                continue
            }
            val x = cx + projected[0] * r
            val y = cy + projected[1] * r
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
    animator: GlobeMapAnimator,
    zoom: Float,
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
    val tracks = animator.updateCities(cities)
    if (cities.isEmpty()) return
    val projection = labels.projected
    // Every dot first, so that a name keeps clear of its neighbours' dots too.
    val named = zoom >= NAMES_FROM_ZOOM || tracks.hasNames
    for (index in cities.indices) {
        val city = cities[index]
        tracks.dot[index] = OFF_SCREEN
        val rankAlpha = cityRankAlpha(city.rank, zoom)
        val isNamed = tracks.isNamed(index)
        if (rankAlpha <= 0f && !isNamed) continue
        projector.project(city.projectionTerms, 0, projection, 0)
        val sx = cx + projection[0] * r
        val sy = cy + projection[1] * r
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
            tracks.dot[index] = labels.block(sx - dotRadius, sy - dotRadius, sx + dotRadius, sy + dotRadius)
        }
    }
    tracks.hasNames = false
    if (!named) return

    val canvas = drawContext.canvas.nativeCanvas
    setUpText(labelPaint, textSize, typeface, Paint.Align.LEFT)
    setUpText(haloPaint, textSize, typeface, Paint.Align.LEFT)
    haloPaint.strokeWidth = textSize * 0.16f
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
            index, isWanted, labels,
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

/** Names of capitals and megacities show from here on, */
private const val NAMES_FROM_ZOOM = 2.5f
/** and those of every city from here. */
private const val ALL_NAMES_FROM_ZOOM = 6f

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

private fun DrawScope.drawGeohashLabels(
    animator: GlobeMapAnimator,
    projector: GlobeMath.PreciseProjector,
    cx: Float, cy: Float, r: Float,
    colors: GlobeColors,
    labelPaint: Paint,
    haloPaint: Paint,
    labelTypeface: Typeface?,
    labelTypefaceBold: Typeface?,
    selectedSize: Float,
    neighborSize: Float,
    labels: LabelPlacer,
    /** Distance from the centre at which a name clears the crosshair. */
    belowCrosshair: Float
) {
    val cells = animator.cells
    val projection = labels.projected
    val tolerance = LABEL_TOLERANCE_DP * density

    // The selected cell first: its name has the first claim on the room. Those selected before
    // claim none, so they may go after it.
    setUpText(labelPaint, selectedSize, labelTypefaceBold ?: labelTypeface, Paint.Align.CENTER)
    animator.selectedCell?.let {
        drawSelectedName(
            it, animator, projector, cx, cy, r, colors, labelPaint, haloPaint, labels, belowCrosshair, tolerance
        )
    }
    for (index in cells.indices) {
        val cell = cells[index]
        if (cell.isSelected || cell.name <= 0f) continue
        drawSelectedName(
            cell, animator, projector, cx, cy, r, colors, labelPaint, haloPaint, labels, belowCrosshair, tolerance
        )
    }

    setUpText(labelPaint, neighborSize, labelTypeface, Paint.Align.CENTER)
    setUpText(haloPaint, neighborSize, labelTypeface, Paint.Align.CENTER)
    haloPaint.strokeWidth = neighborSize * 0.18f
    val halfHeight = (labelPaint.descent() - labelPaint.ascent()) / 2f
    val toBaseline = (labelPaint.descent() + labelPaint.ascent()) / 2f
    for (index in cells.indices) {
        val cell = cells[index]
        if (!cell.isNeighbor && cell.smallName <= 0f) continue
        projector.project(cell.latitude, cell.longitude, projection, 0)
        val depth = projection[2]
        if (depth <= 0f) {
            cell.smallName = 0f
            continue
        }
        if (cell.smallNameWidth.isNaN()) cell.smallNameWidth = labelPaint.measureText(cell.geohash)
        val x = cx + projection[0] * r
        val y = cy + projection[1] * r
        animator.placeSmallName(cell, labels, x, y, cell.smallNameWidth / 2f, halfHeight, tolerance)
        if (cell.smallName <= 0f) continue
        val alpha = cell.smallName * limbFade(depth)
        labelPaint.color = argb(160 * depth.coerceIn(0.4f, 1f) * alpha, colors.label)
        haloPaint.color = argb(120 * alpha, colors.labelHalo)
        drawContext.canvas.nativeCanvas.drawText(cell.geohash, x, y - toBaseline, haloPaint)
        drawContext.canvas.nativeCanvas.drawText(cell.geohash, x, y - toBaseline, labelPaint)
    }
}

/** The name of the selected cell, or of one that was until a moment ago. */
private fun DrawScope.drawSelectedName(
    cell: GlobeCell,
    animator: GlobeMapAnimator,
    projector: GlobeMath.PreciseProjector,
    cx: Float, cy: Float, r: Float,
    colors: GlobeColors,
    paint: Paint,
    haloPaint: Paint,
    labels: LabelPlacer,
    belowCrosshair: Float,
    tolerance: Float
) {
    val projection = labels.projected
    projector.project(cell.latitude, cell.longitude, projection, 0)
    val depth = projection[2]
    if (depth <= 0f) {
        cell.name = 0f
        return
    }
    if (cell.nameWidth.isNaN()) cell.nameWidth = paint.measureText(cell.geohash)
    val halfHeight = (paint.descent() - paint.ascent()) / 2f
    val clear = belowCrosshair + halfHeight + LABEL_GAP_DP * 2 * density
    val x = cx + projection[0] * r
    val y = animator.placeName(
        cell, labels, x, cell.nameWidth / 2f, halfHeight,
        middle = cy + projection[1] * r,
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
