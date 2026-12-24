package com.bitchat.android.core.ui

import androidx.compose.ui.Alignment
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Eases from one height to the next when the content changes size, so that what is above it glides.
 *
 * Unlike `animateContentSize` this leaves the width alone and does not clip. The content is centred
 * in the changing height, so a line of text that becomes a button of the same line stays in place;
 * [alignment] holds it at the top or bottom instead.
 *
 * It clips nothing itself; put `clipToBounds()` before it where the content may not reach past it.
 */
fun Modifier.easedHeight(
    spec: FiniteAnimationSpec<Float>,
    alignment: Alignment.Vertical = Alignment.CenterVertically,
): Modifier = this then EasedHeightElement(spec, alignment)

private data class EasedHeightElement(
    val spec: FiniteAnimationSpec<Float>,
    val alignment: Alignment.Vertical,
) : ModifierNodeElement<EasedHeightNode>() {
    override fun create() = EasedHeightNode(spec, alignment)

    override fun update(node: EasedHeightNode) {
        node.spec = spec
        node.alignment = alignment
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "easedHeight"
    }
}

private class EasedHeightNode(
    var spec: FiniteAnimationSpec<Float>,
    var alignment: Alignment.Vertical,
) : Modifier.Node(), LayoutModifierNode {
    private var target = UNMEASURED

    /** What a LookaheadScope found the height to become; what is shown gets there step by step. */
    private var finalHeight = UNMEASURED

    /** How much the height shown still differs from the content's own. */
    private var difference by mutableIntStateOf(0)
    private var easing: Job? = null

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        // A LookaheadScope asks for the final height too. Only the height shown is eased; following
        // both would never come to rest.
        if (isLookingAhead) {
            finalHeight = placeable.height
            return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        // In there, the content may be given a little more room every frame. Each step of that is
        // not a new height to set out for.
        val next = if (finalHeight != UNMEASURED) finalHeight else placeable.height
        if (target != UNMEASURED && target != next) easeFrom(target + difference - next)
        target = next
        val eased = (next + difference).coerceAtLeast(0)
        val height = if (finalHeight != UNMEASURED) constraints.constrainHeight(eased) else eased
        return layout(placeable.width, height) {
            placeable.place(0, alignment.align(placeable.height, height))
        }
    }

    // Asked for a size only, the content answers; measuring here would take it for a change.
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) =
        measurable.minIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) =
        measurable.maxIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) =
        measurable.minIntrinsicHeight(width)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) =
        measurable.maxIntrinsicHeight(width)

    private fun easeFrom(start: Int) {
        easing?.cancel()
        difference = start
        easing = coroutineScope.launch {
            Animatable(start.toFloat()).animateTo(0f, spec) { difference = value.roundToInt() }
        }
    }

    override fun onReset() {
        target = UNMEASURED
        finalHeight = UNMEASURED
        difference = 0
    }

    private companion object {
        const val UNMEASURED = -1
    }
}
