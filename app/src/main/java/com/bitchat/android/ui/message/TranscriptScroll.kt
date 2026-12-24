package com.bitchat.android.ui.message

import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.currentCoroutineContext

/** Further from the newest message than this, following jumps there rather than scrolling past all. */
private const val MaxAnimatedFollowDistance = 12

internal fun LazyListState.isAtRestOnLatest(): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0 && !isScrollInProgress

/** Brings the newest message into view: gliding from nearby, at once from far up. */
internal suspend fun LazyListState.followToLatest() {
    // A scroll that goes nowhere would still cut short the movement of an arrival.
    if (isAtRestOnLatest()) return
    if (firstVisibleItemIndex <= MaxAnimatedFollowDistance) glideToLatest() else scrollToItem(0)
}

/**
 * Glides to the newest message in one movement, on the spring of an arrival.
 *
 * `animateScrollToItem` heads for a guessed distance while the message is still out of view, brakes
 * there, and only then sets off for the rest. This aims anew on every frame and keeps its speed, so
 * a wrong guess, or another message on the way, bends the movement instead of interrupting it.
 */
private suspend fun LazyListState.glideToLatest() {
    val timeScale = motionTimeScale()
    if (timeScale <= 0f) {
        scrollToItem(0)
        return
    }
    val spring = FloatSpringSpec(ArrivalDamping, ArrivalStiffness)
    scroll {
        var velocity = 0f
        var lastFrame = withFrameNanos { it }
        while (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0) {
            val frame = withFrameNanos { it }
            val elapsed = ((frame - lastFrame) / timeScale).toLong()
            lastFrame = frame
            val distance = distanceToLatest()
            val left = spring.getValueFromNanos(elapsed, distance, 0f, velocity)
            velocity = spring.getVelocityFromNanos(elapsed, distance, 0f, velocity)
            // The newest message is at the start of the reversed list. The last pixel is not eased.
            val step = if (left < 1f) distance else distance - left
            if (step > 0f && scrollBy(-step) == 0f) break
        }
    }
}

/** How much slower than designed the system plays animations; 0 when they are turned off. */
internal suspend fun motionTimeScale(): Float =
    currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f

/** Exact once the newest message is in view; until then its unseen neighbours count as average. */
private fun LazyListState.distanceToLatest(): Float {
    val visible = layoutInfo.visibleItemsInfo
    val averageSize = if (visible.isEmpty()) 0f else visible.sumOf { it.size }.toFloat() / visible.size
    return firstVisibleItemIndex * averageSize + firstVisibleItemScrollOffset
}
