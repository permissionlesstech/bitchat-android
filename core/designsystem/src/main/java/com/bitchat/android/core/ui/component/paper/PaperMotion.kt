package com.bitchat.android.core.ui.component.paper

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateBounds
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.easedHeight
import com.bitchat.android.ui.theme.BitchatMotion

/** How a [PaperReveal] makes room for what it shows. */
enum class PaperRevealStyle(private val enter: EnterTransition, private val exit: ExitTransition) {
    /** A row, card or line in a column: what is below glides out of the way. */
    Row(
        fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(room(), Alignment.Top, clip = false),
        fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically(room(), Alignment.Top, clip = false),
    ),

    /** A bar that comes out from under what is above it. */
    Bar(
        expandVertically(room(), Alignment.Bottom),
        shrinkVertically(room(), Alignment.Bottom),
    ),

    /**
     * A glyph, badge or button in a row: what is beside it glides out of the way, and what is below
     * the row if it is taller than the rest of it.
     */
    Inline(
        fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandIn(room(), AbsoluteAlignment.CenterLeft, clip = false),
        fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkOut(room(), AbsoluteAlignment.CenterLeft, clip = false),
    ),

    /** Something that floats or keeps its room, so nothing else has to move. */
    Overlay(
        fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(tween(BitchatMotion.STANDARD_MS), 0.8f),
        fadeOut(tween(BitchatMotion.QUICK_MS)) + scaleOut(tween(BitchatMotion.QUICK_MS), 0.8f),
    ),
    ;

    internal val clip: Modifier get() = if (this == Row) ClipBelow else Modifier

    // Compose does not mirror these for scripts written from the right.
    internal fun enter(direction: LayoutDirection) =
        if (this == Inline && direction == LayoutDirection.Rtl) InlineRtlEnter else enter

    internal fun exit(direction: LayoutDirection) =
        if (this == Inline && direction == LayoutDirection.Rtl) InlineRtlExit else exit
}

private val InlineRtlEnter =
    fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandIn(room(), AbsoluteAlignment.CenterRight, clip = false)
private val InlineRtlExit =
    fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkOut(room(), AbsoluteAlignment.CenterRight, clip = false)

/**
 * Keeps what is still on its way in or out from lying over what is below it, which has yet to make
 * room. Not over the shadow of a card, which reaches past it.
 */
private val ClipBelow = Modifier.clip(object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rectangle(
        Rect(-FAR_OUT, -FAR_OUT, FAR_OUT, size.height + with(density) { ShadowRoom.toPx() })
    )
})

private val ShadowRoom = 12.dp
private const val FAR_OUT = 1e5f

private fun <T> room(): FiniteAnimationSpec<T> = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)

/**
 * Shows [content] while there is a [value]. Use it in place of `value?.let { }` and
 * `if (value == null) return`: the last value stays on screen until it has left.
 *
 * Padding and gaps go inside [content]. On [modifier], or from the `spacedBy` of a parent, they
 * come and go in one frame.
 */
@Composable
fun <T : Any> PaperReveal(
    value: T?,
    modifier: Modifier = Modifier,
    style: PaperRevealStyle = PaperRevealStyle.Row,
    content: @Composable (T) -> Unit,
) {
    val held = remember { Held<T>() }
    if (value != null) held.value = value
    val direction = LocalLayoutDirection.current
    AnimatedVisibility(value != null, modifier.then(style.clip), style.enter(direction), style.exit(direction)) {
        (value ?: held.value)?.let { content(it) }
    }
}

/** Shows [content] while [visible]. Use it in place of `if (visible) { }`. */
@Composable
fun PaperReveal(
    visible: Boolean,
    modifier: Modifier = Modifier,
    style: PaperRevealStyle = PaperRevealStyle.Row,
    content: @Composable () -> Unit,
) = PaperReveal(Unit.takeIf { visible }, modifier, style) { content() }

/**
 * One thing turning into another: a spinner into a list, an icon into the next. The old one fades
 * out, the new one fades in and the room they take eases from one size to the other.
 *
 * [content] has to draw the state it is given, not the current one. States with the same
 * [contentKey] are the same thing with other data, and do not fade.
 */
@Composable
fun <S> PaperSwap(
    state: S,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.TopStart,
    contentKey: (S) -> Any? = { it },
    content: @Composable (S) -> Unit,
) {
    val direction = LocalLayoutDirection.current
    // AnimatedContent lays out from the left whatever the script.
    val placement = remember(alignment, direction) {
        Alignment { size, space, _ -> alignment.align(size, space, direction) }
    }
    AnimatedContent(
        targetState = state,
        modifier = modifier.then(ClipBelow),
        contentAlignment = placement,
        contentKey = contentKey,
        transitionSpec = {
            fadeIn(tween(BitchatMotion.STANDARD_MS)) togetherWith fadeOut(tween(BitchatMotion.QUICK_MS)) using
                SizeTransform(clip = false) { _, _ -> room() }
        },
        label = "paperSwap",
    ) { content(it) }
}

/**
 * [items] in a row, column or flow, for the few that need no lazy list. Each one eases in, out and
 * to its new place. Those of the first composition are simply there.
 *
 * [container] lays them out. In a lazy list give every item a key, labels included, and `Modifier.animateItem()`,
 * or `itemMotion()` where items also change their own height.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun <T : Any> PaperRevealEach(
    items: List<T>,
    itemKey: (T) -> Any,
    style: PaperRevealStyle = PaperRevealStyle.Row,
    container: @Composable (@Composable () -> Unit) -> Unit,
    content: @Composable (T) -> Unit,
) {
    val direction = LocalLayoutDirection.current
    val rows = remember { HeldRows<T>() }
    val shown = rows.update(items, itemKey)
    LookaheadScope {
        container {
            shown.forEach { row ->
                key(row.key) {
                    AnimatedVisibility(row.visibility, style.clip, style.enter(direction), style.exit(direction)) {
                        // Inside, as it would give an arriving row its full room at once.
                        Box(Modifier.animateBounds(this@LookaheadScope, boundsTransform = Gliding)) {
                            content(row.value)
                        }
                    }
                }
            }
        }
    }
}

/** For text that may wrap to another number of lines: what is below it glides. */
fun Modifier.easedTextHeight(): Modifier = clipToBounds().easedHeight(room(), Alignment.Top)

@OptIn(ExperimentalSharedTransitionApi::class)
private val Gliding = BoundsTransform { _, _ -> room() }

private class Held<T : Any> {
    var value: T? = null
}

private class HeldRow<T>(val key: Any, var value: T, isThere: Boolean) {
    val visibility = MutableTransitionState(isThere)
}

/** The items on screen: the current ones, and between them those still on their way out. */
private class HeldRows<T> {
    private var rows: List<HeldRow<T>>? = null

    fun update(items: List<T>, itemKey: (T) -> Any): List<HeldRow<T>> {
        val before = rows
        val known = before.orEmpty().associateBy { it.key }
        val next = items.mapTo(ArrayList()) { item ->
            val key = itemKey(item)
            (known[key] ?: HeldRow(key, item, isThere = before == null)).also {
                it.value = item
                it.visibility.targetState = true
            }
        }
        val current = next.mapTo(HashSet()) { it.key }
        before.orEmpty().forEachIndexed { index, row ->
            if (row.key in current) return@forEachIndexed
            row.visibility.targetState = false
            // Read here, so that the end of its exit asks for the update that lets go of it.
            val hasLeft = row.visibility.isIdle && !row.visibility.currentState
            if (!hasLeft) {
                // After the nearest one before it that is still here; that itself may just have left.
                val previous = (index - 1 downTo 0).map { next.indexOf(before.orEmpty()[it]) }.firstOrNull { it >= 0 }
                next.add((previous ?: -1) + 1, row)
            }
        }
        rows = next
        return next
    }
}
