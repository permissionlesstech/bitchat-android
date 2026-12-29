package com.bitchat.android.ui.media

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.toSize
import com.bitchat.android.ui.theme.BitchatMotion
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** As close as a photo can be brought, and how close a double tap brings it. */
internal const val MAX_PHOTO_ZOOM = 5f
internal const val DOUBLE_TAP_ZOOM = 2.5f

/** How far a photo is zoomed in, and which part of it is in view. */
@Stable
internal class PhotoZoom(
    /** Of the picture in pixels, of which only the proportions count. */
    private val picture: Size
) {
    var scale by mutableFloatStateOf(1f)
        private set

    /** How far the middle of the photo is from the middle of the screen. */
    var offset by mutableStateOf(Offset.Zero)
        private set

    private var screen = Size.Zero

    val isZoomedIn: Boolean get() = scale > 1f

    fun onScreen(size: Size) {
        screen = size
        offset = withinReach(offset, scale)
    }

    /** Zooms by [factor] around [centroid], which stays under the fingers, and moves by [pan]. */
    fun transform(centroid: Offset, pan: Offset, factor: Float) {
        val next = (scale * factor).coerceIn(1f, MAX_PHOTO_ZOOM)
        val fromMiddle = centroid - screen.center
        offset = withinReach(fromMiddle - (fromMiddle - offset) * (next / scale) + pan, next)
        scale = next
    }

    /** Whether there is more of the photo to see by moving it sideways by [pan]. */
    fun canPanSideways(pan: Float): Boolean = withinReach(offset + Offset(pan, 0f), scale).x != offset.x

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /** Brings the spot at [position] close, or the whole photo back into view. */
    suspend fun toggle(position: Offset) {
        val startScale = scale
        val startOffset = offset
        val endScale = if (isZoomedIn) 1f else DOUBLE_TAP_ZOOM
        val fromMiddle = position - screen.center
        val endOffset = if (isZoomedIn) Offset.Zero else withinReach(fromMiddle * (1f - endScale), endScale)
        animate(0f, 1f, animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) { at, _ ->
            scale = startScale + (endScale - startScale) * at
            offset = startOffset + (endOffset - startOffset) * at
        }
    }

    /** The photo's edge never leaves the screen's, and a side that fits stays in the middle. */
    private fun withinReach(offset: Offset, scale: Float): Offset {
        if (screen.minDimension <= 0f || picture.minDimension <= 0f) return Offset.Zero
        val fit = min(screen.width / picture.width, screen.height / picture.height)
        val reachX = max(0f, (picture.width * fit * scale - screen.width) / 2)
        val reachY = max(0f, (picture.height * fit * scale - screen.height) / 2)
        return Offset(offset.x.coerceIn(-reachX, reachX), offset.y.coerceIn(-reachY, reachY))
    }
}

/**
 * Pinching and double tapping a photo, and moving it while it is zoomed in. Whatever this has no
 * use for is left to what is around: a swipe to the next photo, also from the edge of a zoomed one.
 */
internal fun Modifier.zoomable(zoom: PhotoZoom): Modifier = this
    .onSizeChanged { zoom.onScreen(it.toSize()) }
    .pointerInput(zoom) {
        coroutineScope {
            // Both listen at once. This block only starts with the first touch, and one that is
            // dispatched for later would miss it.
            launch(start = CoroutineStart.UNDISPATCHED) {
                detectTapGestures(onDoubleTap = { launch { zoom.toggle(it) } })
            }
            launch(start = CoroutineStart.UNDISPATCHED) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    // One finger moves a zoomed photo or turns the page: settled by its first
                    // clear movement. Two fingers always zoom.
                    var isMine = false
                    var travelled = Offset.Zero
                    var changes: List<PointerInputChange>
                    do {
                        val event = awaitPointerEvent()
                        changes = event.changes
                        val pan = event.calculatePan()
                        if (changes.count { it.pressed } > 1) isMine = true
                        if (!isMine && zoom.isZoomedIn) {
                            if (changes.any { it.isConsumed }) break
                            travelled += pan
                            if (travelled.getDistance() > viewConfiguration.touchSlop) {
                                val isSideways = abs(travelled.x) > abs(travelled.y)
                                if (isSideways && !zoom.canPanSideways(travelled.x)) break
                                isMine = true
                            }
                        }
                        if (isMine) {
                            val centroid = event.calculateCentroid(useCurrent = false)
                            // Unspecified while a finger is lifted.
                            if (centroid.isValid()) zoom.transform(centroid, pan, event.calculateZoom())
                            changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (changes.any { it.pressed })
                }
            }
        }
    }
    .graphicsLayer {
        scaleX = zoom.scale
        scaleY = zoom.scale
        translationX = zoom.offset.x
        translationY = zoom.offset.y
    }

private fun Offset.isValid(): Boolean = this != Offset.Unspecified
