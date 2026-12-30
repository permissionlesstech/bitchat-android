package com.bitchat.android.ui.geohash

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import com.bitchat.android.geohash.Geohash
import com.bitchat.android.ui.globe.GlobeMarker
import com.bitchat.android.ui.globe.GlobeMath
import com.bitchat.android.ui.globe.GlobeState

/** What the map picker shows over the globe, and the moves that change the globe and card together. */
@Stable
internal class GeohashPickerState(
    val globe: GlobeState,
    private val focusManager: FocusManager
) {
    val entry = GeohashEntry()

    /** Geohashes of a tapped cluster, shown as a pick list until one is chosen. */
    var cluster: List<String>? by mutableStateOf(null)
        private set
    var hasInteracted by mutableStateOf(false)
        private set

    fun onTouched() {
        hasInteracted = true
    }

    /** For every move of the map that does not come from the text field. */
    fun leaveField() {
        entry.followMap()
        focusManager.clearFocus()
    }

    fun showOnMap(geohash: String) {
        val (lat, lon) = Geohash.decodeToCenter(geohash)
        val zoom = GlobeMath.zoomForPrecision(geohash.length, globe.baseRadiusPx, globe.screenMinPx)
        globe.animateTo(lat, lon, zoom, geohash.length, durationMs = 650)
    }

    fun focusChannel(geohash: String) {
        leaveField()
        showOnMap(geohash)
    }

    fun onMarkerTap(marker: GlobeMarker) {
        hasInteracted = true
        if (!marker.isCluster) {
            cluster = null
            focusChannel(marker.primary.geohash)
            return
        }
        leaveField()
        cluster = marker.channels.map { it.geohash }
        val (lat, lon) = marker.centroid
        val zoom = (globe.zoom * CLUSTER_ZOOM_STEP).coerceAtMost(GlobeMath.MAX_ZOOM)
        globe.animateTo(lat, lon, zoom, null, durationMs = 600)
    }

    fun onBackgroundTap() {
        cluster = null
        leaveField()
    }

    fun pickFromCluster(geohash: String) {
        cluster = null
        focusChannel(geohash)
    }

    fun closeCluster() {
        cluster = null
    }

    fun zoomIn() {
        leaveField()
        globe.animatePrecision(globe.precision + 1)
    }

    fun zoomOut() {
        leaveField()
        globe.zoomOut()
    }

    fun showWholeGlobe() {
        leaveField()
        cluster = null
        globe.animateTo(
            globe.centerLat,
            globe.centerLon,
            GlobeMath.MIN_ZOOM,
            1,
            durationMs = 700
        )
    }

    private companion object {
        const val CLUSTER_ZOOM_STEP = 2.6f
    }
}
