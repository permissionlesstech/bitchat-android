package com.bitchat.android.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Eases from one height to the next when the content changes size, so that what is above it glides.
 *
 * Unlike `animateContentSize` this leaves the width alone and does not clip. The content is centred
 * in the changing height, so a line of text that becomes a button of the same line stays in place.
 */
internal fun Modifier.easedHeight(spec: FiniteAnimationSpec<Float>): Modifier =
    this then EasedHeightElement(spec)

private data class EasedHeightElement(
    val spec: FiniteAnimationSpec<Float>,
) : ModifierNodeElement<EasedHeightNode>() {
    override fun create() = EasedHeightNode(spec)

    override fun update(node: EasedHeightNode) {
        node.spec = spec
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "easedHeight"
    }
}

private class EasedHeightNode(
    var spec: FiniteAnimationSpec<Float>,
) : Modifier.Node(), LayoutModifierNode {
    private var target = UNMEASURED

    /** How much the height shown still differs from the content's own. */
    private var difference by mutableIntStateOf(0)
    private var easing: Job? = null

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        if (target != UNMEASURED && target != placeable.height) {
            easeFrom(target + difference - placeable.height)
        }
        target = placeable.height
        val height = (placeable.height + difference).coerceAtLeast(0)
        return layout(placeable.width, height) {
            placeable.place(0, (height - placeable.height) / 2)
        }
    }

    private fun easeFrom(start: Int) {
        easing?.cancel()
        difference = start
        easing = coroutineScope.launch {
            Animatable(start.toFloat()).animateTo(0f, spec) { difference = value.roundToInt() }
        }
    }

    override fun onReset() {
        target = UNMEASURED
        difference = 0
    }

    private companion object {
        const val UNMEASURED = -1
    }
}
