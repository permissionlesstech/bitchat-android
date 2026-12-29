package com.bitchat.android.core.ui.component.button

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** Two taps this close together are part of one triple tap. */
internal const val QUICK_TAP_WINDOW_MS = 300L

/**
 * Three quick taps on one spot of the screen, of which the first already does something.
 *
 * A button that opens a page would otherwise have to wait and see whether more taps follow. This
 * lets it open the page at once: it tells [start] where it was, and [catchQuickTaps], around every
 * page, takes the taps that follow there before whatever has come to lie under the finger.
 */
@Stable
class QuickTaps {
    private var spot = Rect.Zero
    private var count = 0
    private var lastTapMs = 0L

    /** The first tap, on a button that takes up [spot] of the root. */
    fun start(spot: Rect, nowMs: Long) {
        this.spot = spot
        count = 1
        lastTapMs = nowMs
    }

    /** Whether a touch now at [position] continues the taps that were started. */
    fun continuesAt(position: Offset, nowMs: Long): Boolean =
        count > 0 && nowMs - lastTapMs <= QUICK_TAP_WINDOW_MS && spot.contains(position)

    /** Counts a tap that [continuesAt] the spot. True for the third. */
    fun add(nowMs: Long): Boolean {
        count += 1
        lastTapMs = nowMs
        if (count < 3) return false
        count = 0
        return true
    }
}

/** Takes the second and third of the [taps], wherever in here they were started. */
fun Modifier.catchQuickTaps(taps: QuickTaps, onTripleTap: () -> Unit): Modifier =
    pointerInput(taps) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!taps.continuesAt(down.position, down.uptimeMillis)) return@awaitEachGesture
            down.consume()
            var nowMs: Long
            do {
                val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                changes.forEach { it.consume() }
                nowMs = changes.maxOf { it.uptimeMillis }
            } while (changes.any { it.pressed })
            if (taps.add(nowMs)) onTripleTap()
        }
    }

/** How far beside a button a quick second tap still counts. */
internal val QuickTapSlop = 12.dp
