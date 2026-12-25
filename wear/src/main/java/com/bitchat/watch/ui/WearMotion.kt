package com.bitchat.watch.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.wear.compose.foundation.LocalReduceMotion
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.ui.theme.BitchatMotion

// The shared motion helpers on the watch. Compose follows the system's animation speed by itself,
// but not the watch's own reduced-motion setting; with that on, everything here changes at once.

/** A tween of [millis], or none with reduced motion. */
@Composable
internal fun <T> wearTween(millis: Int): FiniteAnimationSpec<T> =
    if (LocalReduceMotion.current) snap() else tween(millis)

/** [PaperReveal] that respects reduced motion. */
@Composable
internal fun <T : Any> WearReveal(
    value: T?,
    modifier: Modifier = Modifier,
    style: PaperRevealStyle = PaperRevealStyle.Row,
    content: @Composable (T) -> Unit,
) {
    if (LocalReduceMotion.current) {
        value?.let { Box(modifier, propagateMinConstraints = true) { content(it) } }
    } else {
        PaperReveal(value, modifier, style, content)
    }
}

/** [WearReveal] for something that is either there or not. */
@Composable
internal fun WearReveal(
    visible: Boolean,
    modifier: Modifier = Modifier,
    style: PaperRevealStyle = PaperRevealStyle.Row,
    content: @Composable () -> Unit,
) = WearReveal(Unit.takeIf { visible }, modifier, style) { content() }

/** [PaperSwap] that respects reduced motion. */
@Composable
internal fun <S> WearSwap(
    state: S,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    contentKey: (S) -> Any? = { it },
    content: @Composable (S) -> Unit,
) {
    if (LocalReduceMotion.current) {
        Box(modifier, contentAlignment = alignment) { content(state) }
    } else {
        PaperSwap(state, modifier, alignment, contentKey, content)
    }
}

/** For a count: another digit moves what is beside it over, instead of pushing it. */
@Composable
internal fun Modifier.easedCountWidth(): Modifier =
    animateContentSize(wearTween(BitchatMotion.QUICK_MS))

/** `easedTextHeight` that respects reduced motion. */
@Composable
internal fun Modifier.wearEasedTextHeight(): Modifier =
    if (LocalReduceMotion.current) this else easedTextHeight()
