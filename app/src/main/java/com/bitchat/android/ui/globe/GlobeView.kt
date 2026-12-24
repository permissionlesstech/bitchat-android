package com.bitchat.android.ui.globe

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import com.bitchat.android.nostr.GeohashChannelActivity
import kotlin.math.min
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

private class Star(val x: Float, val y: Float, val radius: Float, val alpha: Float)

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

private const val COASTLINE_WIDTH_PX = 1.4f
private const val BORDER_WIDTH_PX = 1.2f

private const val CROSSHAIR_GAP_DP = 5f
/** From the crosshair's centre to the tips of its arms. */
private const val CROSSHAIR_REACH_DP = 14f
