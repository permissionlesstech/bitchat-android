package com.bitchat.android.ui.globe

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.provider.Settings
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.bitchat.android.nostr.geohash.GeohashChannelActivity

/** Draws the activity circles, and remembers where they are for taps and how far each has faded in. */
internal class GlobeMarkerLayer(durationScale: Float) {
    /** What was drawn last, for the tap handler. */
    val layout = GlobeMarkerLayout()
    private val animator = GlobeMarkerAnimator(durationScale = durationScale)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun DrawScope.drawMarkers(
        markers: List<GlobeMarker>,
        colors: GlobeActivityColors,
        selectedGeohash: String,
        pulse: State<Float>,
        typeface: Typeface?
    ) {
        layout.markers = markers
        val nowSeconds = System.currentTimeMillis() / 1000
        val frames = animator.frame(
            markers = markers,
            nowNanos = System.nanoTime(),
            selectedGeohash = selectedGeohash,
            labelRadius = LABEL_MIN_RADIUS_DP * density,
            nowSeconds = nowSeconds
        )
        // Read the animation clock only while something moves: entering, leaving or
        // pulsing markers. A settled, quiet globe then stops redrawing this layer.
        val anyRecent = markers.any {
            it.messages > 0 && nowSeconds - it.lastActiveAt < MARKER_RECENT_SECONDS
        }
        val pulsePhase = if (anyRecent || animator.isAnimating) pulse.value else 0f
        drawGlobeMarkers(
            frames = frames,
            colors = colors,
            pulsePhase = pulsePhase,
            textPaint = textPaint,
            typeface = typeface,
            density = density
        )
    }
}

internal fun DrawScope.layoutMarkers(state: GlobeState, activity: List<GeohashChannelActivity>): List<GlobeMarker> =
    if (state.baseRadiusPx <= 0f || activity.isEmpty()) {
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
            density = density
        )
    }

internal fun animatorDurationScale(context: Context): Float = Settings.Global.getFloat(
    context.contentResolver,
    Settings.Global.ANIMATOR_DURATION_SCALE,
    1f
)
