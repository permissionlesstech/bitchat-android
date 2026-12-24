package com.bitchat.android.core.ui.component.paper

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.flow.conflate

/** What a lazy list shows, and whether its items are to glide to new places. See [itemMotion]. */
@Stable
internal class ArrangedItems<T>(initial: T) {
    var current by mutableStateOf(initial)
        internal set
    var isRearranged by mutableStateOf(false)
        internal set
}

/**
 * [items] for a lazy list whose items use [itemMotion]. [arrangementOf] tells which items there are
 * and in what order. They arrive here a frame late: told to glide by the composition that brings the
 * new items, those already shown would only know of it after they have been placed.
 */
@Composable
internal fun <T> rememberArrangedItems(items: T, arrangementOf: (T) -> Any): ArrangedItems<T> {
    val arranged = remember { ArrangedItems(items) }
    val latest by rememberUpdatedState(items)
    LaunchedEffect(arranged) {
        // One after the other, so that items that change on every frame still get through.
        snapshotFlow { latest }.conflate().collect { next ->
            arranged.isRearranged = arrangementOf(next) != arrangementOf(arranged.current)
            arranged.current = next
            if (arranged.isRearranged) {
                repeat(2) { withFrameNanos { } }
                arranged.isRearranged = false
            }
        }
    }
    return arranged
}

/**
 * `animateItem()` for a list whose items also ease their own height. They glide to a new place only
 * when others came or went. An item that grows by itself moves those below frame by frame already;
 * gliding after it as well, they would lag behind and cover it.
 */
internal fun LazyItemScope.itemMotion(items: ArrangedItems<*>): Modifier = Modifier.animateItem(
    fadeInSpec = tween(BitchatMotion.STANDARD_MS),
    placementSpec = if (items.isRearranged) tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing) else null,
    fadeOutSpec = tween(BitchatMotion.QUICK_MS)
)
