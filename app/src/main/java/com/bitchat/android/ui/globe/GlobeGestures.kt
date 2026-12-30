package com.bitchat.android.ui.globe

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker

/**
 * Dragging turns the globe and flings it on, pinching zooms, a tap goes to the marker or the place
 * under it, and a double tap zooms in there.
 */
internal fun Modifier.globeGestures(
    state: GlobeState,
    markerLayout: GlobeMarkerLayout,
    density: Float,
    onMarkerTap: State<((GlobeMarker) -> Unit)?>,
    onBackgroundTap: State<(() -> Unit)?>
): Modifier = pointerInput(state) {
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
            onMarkerTap.value?.let {
                markerLayout.hitTest(downPos, MARKER_TAP_SLOP_DP * density)
            }
        } else null
        if (tappedMarker != null) {
            lastTapTime = 0L
            onMarkerTap.value?.invoke(tappedMarker)
        } else if (isTap) {
            onBackgroundTap.value?.invoke()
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

private const val MARKER_TAP_SLOP_DP = 12f
