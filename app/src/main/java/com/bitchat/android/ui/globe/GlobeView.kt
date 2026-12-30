package com.bitchat.android.ui.globe

import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import com.bitchat.android.nostr.geohash.GeohashChannelActivity
import com.bitchat.android.ui.theme.BitchatMotion
import kotlin.math.min
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

private class Star(val x: Float, val y: Float, val radius: Float, val alpha: Float)

/**
 * Where the globe sits on the canvas in one frame, and the place that faces the viewer, with
 * everything that is computed from it once per frame.
 */
internal class GlobeFrame(
    val cx: Float,
    val cy: Float,
    val r: Float,
    val centerLat: Double,
    val centerLon: Double
) {
    val projector = GlobeMath.PreparedProjector(centerLat, centerLon)
    val preciseProjector = GlobeMath.PreciseProjector(centerLat, centerLon)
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
    val density = LocalDensity.current

    val stars = remember { scatterStars() }
    val renderer = remember { GlobeRenderer() }
    val shading = remember { GlobeShading() }
    val labels = remember { GlobeLabelPainter() }
    val labelStyle = remember(labelTypeface, labelTypefaceBold, density) {
        GlobeLabelStyle(labelTypeface, labelTypefaceBold, density)
    }

    val animationScale = remember { animatorDurationScale(view.context) }
    val markerLayer = remember { GlobeMarkerLayer(durationScale = animationScale) }
    val mapAnimator = remember { GlobeMapAnimator(durationScale = animationScale) }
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
    val currentOnMarkerTap = rememberUpdatedState(onMarkerTap)
    val currentOnBackgroundTap = rememberUpdatedState(onBackgroundTap)

    val pulse by rememberInfiniteTransition(label = "crosshair").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "crosshairAlpha"
    )

    GlobeEffects(state, view)

    Box(modifier = modifier.onGloballyPositioned { origin = it.positionInRoot() }) {
        // Static background: its layer is recorded once and only replayed afterwards.
        Canvas(modifier = Modifier.matchParentSize().graphicsLayer()) {
            drawStars(stars, colors.star)
        }

        Canvas(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer()
                .onSizeChanged { size: IntSize ->
                    val minDim = min(size.width, size.height).toFloat()
                    state.setViewport(minDim * 0.44f, minDim)
                }
                .globeGestures(
                    state, markerLayer.layout, density.density, currentOnMarkerTap, currentOnBackgroundTap
                )
        ) {
            if (state.baseRadiusPx <= 0f) return@Canvas
            val frame = GlobeFrame(
                size.width / 2f, size.height / 2f, state.globeRadiusPx, state.centerLat, state.centerLon
            )
            drawGlobe(
                frame, state.selectedGeohash, land, borders, bordersAlpha, colors, shading, renderer, mapAnimator
            )
            with(labels) {
                // The names keep clear of the circles, so both layers lay them out alike.
                val markers = if (activityColors == null) emptyList() else layoutMarkers(state, activity)
                beginFrame(frame, mapAnimator.selectedCell, obstacles, origin, markers)
                drawGeohashLabels(frame, mapAnimator, colors, labelStyle)
                drawCities(frame, cities, mapAnimator, state.zoom, colors, labelStyle)
            }
            // Only while something is on its way: a settled map stops redrawing.
            if (mapAnimator.isAnimating) redrawWith(markerPulse)
        }

        // The crosshair pulses forever; its own layer keeps that from re-drawing the globe.
        Canvas(modifier = Modifier.matchParentSize().graphicsLayer()) {
            drawCrosshair(colors.accent.copy(alpha = if (state.isInMotion) 0.9f else pulse))
        }
        // Activity markers get their own layer, above the crosshair so a centered marker's
        // count stays readable; their pulse never redraws the globe geometry.
        if (activityColors != null) {
            Canvas(modifier = Modifier.matchParentSize().graphicsLayer()) {
                with(markerLayer) {
                    drawMarkers(
                        layoutMarkers(state, activity),
                        activityColors,
                        state.selectedGeohash,
                        markerPulse,
                        typeface = labelTypefaceBold ?: labelTypeface
                    )
                }
            }
        }
    }
}

/** Has the canvas drawn again on the next frame, by reading a [clock] that never stands still. */
private fun redrawWith(clock: State<Float>): Float = clock.value

/** Plays the opening rotation, and ticks for each cell that is dragged across. */
@Composable
private fun GlobeEffects(state: GlobeState, view: View) {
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
}

private fun scatterStars(): List<Star> {
    val rnd = kotlin.random.Random(42)
    return List(160) {
        Star(
            x = rnd.nextFloat(),
            y = rnd.nextFloat(),
            radius = 0.6f + rnd.nextFloat() * 1.5f,
            alpha = 0.15f + rnd.nextFloat() * 0.55f
        )
    }
}

private fun DrawScope.drawStars(stars: List<Star>, color: Color) {
    stars.forEach { star ->
        drawCircle(
            color = color.copy(alpha = color.alpha * star.alpha),
            radius = star.radius * density,
            center = Offset(star.x * size.width, star.y * size.height)
        )
    }
}

/** The sphere, its geography and shading and, over them, the cells around [selected]. */
private fun DrawScope.drawGlobe(
    frame: GlobeFrame,
    selected: String,
    land: List<LandData.Ring>,
    borders: List<LandData.Ring>,
    bordersAlpha: Float,
    colors: GlobeColors,
    shading: GlobeShading,
    renderer: GlobeRenderer,
    animator: GlobeMapAnimator
) {
    val cx = frame.cx
    val cy = frame.cy
    val r = frame.r
    val center = Offset(cx, cy)
    shading.update(cx, cy, r, colors)
    drawCircle(brush = shading.atmosphere, radius = r * ATMOSPHERE_SCALE, center = center)
    drawCircle(brush = shading.ocean, radius = r, center = center)

    with(renderer) {
        beginFrame(size.width, size.height)
        drawGraticule(frame.preciseProjector, cx, cy, r, colors.graticule)
        drawLand(
            land = land,
            projector = frame.projector,
            cx = cx,
            cy = cy,
            r = r,
            centerLat = frame.centerLat,
            centerLon = frame.centerLon,
            fill = colors.land,
            coastline = colors.coastline,
            coastlineWidth = COASTLINE_WIDTH_PX
        )
        val border = colors.border.copy(alpha = colors.border.alpha * bordersAlpha)
        drawBorders(borders, frame.projector, cx, cy, r, border, BORDER_WIDTH_PX)
    }

    // Sphere shading: dark limb + night side for 3D depth
    drawCircle(brush = shading.limb, radius = r + 1, center = center)
    drawCircle(brush = shading.night, radius = r + 1, center = center)

    animator.beginFrame(System.nanoTime())
    animator.updateCells(selected)
    with(renderer) {
        drawGeohashGrid(animator.cells, frame.preciseProjector, cx, cy, r, colors.accent, colors.grid)
    }
}

private fun DrawScope.drawCrosshair(color: Color) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val gap = CROSSHAIR_GAP_DP * density
    val len = (CROSSHAIR_REACH_DP - CROSSHAIR_GAP_DP) * density
    val strokeW = 1.6f * density
    drawLine(color, Offset(cx - gap - len, cy), Offset(cx - gap, cy), strokeW)
    drawLine(color, Offset(cx + gap, cy), Offset(cx + gap + len, cy), strokeW)
    drawLine(color, Offset(cx, cy - gap - len), Offset(cx, cy - gap), strokeW)
    drawLine(color, Offset(cx, cy + gap), Offset(cx, cy + gap + len), strokeW)
    drawCircle(color, radius = 1.8f * density, center = Offset(cx, cy))
}

private const val COASTLINE_WIDTH_PX = 1.4f
private const val BORDER_WIDTH_PX = 1.2f
private const val CROSSHAIR_GAP_DP = 5f
/** From the crosshair's centre to the tips of its arms. */
internal const val CROSSHAIR_REACH_DP = 14f
