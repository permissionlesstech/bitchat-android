package com.bitchat.android.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Keeps the content of a row in step with the rows above it when the row gets shorter at its lower
 * end during an arrival.
 *
 * The list stands on its lower edge. A row that loses its time label there would drop by the
 * label's height at once, while the rows above glide. This holds the content where it was and lets
 * go of it on [spec], the spring the list moves its rows on, so that together they rise as one.
 *
 * Only while [enabled]; otherwise a change of height is shown as it is.
 */
internal fun Modifier.riseWithList(enabled: Boolean, spec: AnimationSpec<Float>): Modifier =
    this then RiseWithListElement(enabled, spec)

private data class RiseWithListElement(
    val enabled: Boolean,
    val spec: AnimationSpec<Float>,
) : ModifierNodeElement<RiseWithListNode>() {
    override fun create() = RiseWithListNode(enabled, spec)

    override fun update(node: RiseWithListNode) {
        node.enabled = enabled
        node.spec = spec
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "riseWithList"
        properties["enabled"] = enabled
    }
}

private class RiseWithListNode(
    var enabled: Boolean,
    var spec: AnimationSpec<Float>,
) : Modifier.Node(), LayoutModifierNode {
    private var height = UNMEASURED
    private var held by mutableFloatStateOf(0f)
    private var release: Job? = null

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        val lost = height - placeable.height
        if (enabled && height != UNMEASURED && lost > 0) letGoFrom(lost.toFloat())
        height = placeable.height
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) { translationY = -held }
        }
    }

    /** Started while measuring, like the list's own placement animation, so both begin together. */
    private fun letGoFrom(lost: Float) {
        release?.cancel()
        held = lost
        release = coroutineScope.launch {
            Animatable(lost).animateTo(0f, spec) { held = value }
        }
    }

    override fun onReset() {
        height = UNMEASURED
        held = 0f
    }

    private companion object {
        const val UNMEASURED = -1
    }
}
