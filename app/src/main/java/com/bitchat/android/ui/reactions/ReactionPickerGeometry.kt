package com.bitchat.android.ui.reactions

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs

/** Where the emoji bar and its slots are on screen, in root coordinates. */
internal data class ReactionSlots(val bar: Rect, val centersX: List<Float>)

/** Distances that decide when the finger captures an emoji, in pixels. */
internal data class SnapMetrics(
    /** How close to the bar the finger must come before the nearest emoji grabs it. */
    val captureDistance: Float,
    /** How far it may then drift before letting go. Larger than [captureDistance], so it sticks. */
    val releaseDistance: Float,
    /** How much nearer a neighbour must be to take over from the current emoji. */
    val switchResistance: Float,
)

/** Index of the emoji that holds a finger at [finger], or -1 when none does. */
internal fun snapToReaction(
    finger: Offset,
    slots: ReactionSlots,
    current: Int,
    metrics: SnapMetrics,
): Int {
    val reach = if (current >= 0) metrics.releaseDistance else metrics.captureDistance
    if (slots.centersX.isEmpty() || !slots.bar.inflate(reach).contains(finger)) return -1
    val nearest = slots.centersX.indices.minBy { abs(finger.x - slots.centersX[it]) }
    val held = slots.centersX.getOrNull(current) ?: return nearest
    val advantage = abs(finger.x - held) - abs(finger.x - slots.centersX[nearest])
    return if (advantage > metrics.switchResistance) nearest else current
}

internal data class ReactionPickerPlacement(val barTop: Float, val menuTop: Float)

/**
 * How far the conversation moves up so that the menu fits under the message, reactions and all.
 * The message stops early enough to leave the emoji bar its place above it.
 */
internal fun reactionPickerLift(
    rowTop: Float,
    rowBottom: Float,
    barHeight: Float,
    menuHeight: Float,
    safeTop: Float,
    safeBottom: Float,
    gap: Float,
): Float {
    val missing = rowBottom + gap + menuHeight - safeBottom
    val spare = rowTop - gap - barHeight - safeTop
    return minOf(missing, spare).coerceAtLeast(0f)
}

/**
 * Puts the emoji bar above the message and the menu below it.
 *
 * Near the top of the screen both go below the message instead. When neither fits, both stay on
 * screen and may cover part of the message, but never each other.
 */
internal fun placeReactionPicker(
    rowTop: Float,
    rowBottom: Float,
    barHeight: Float,
    menuHeight: Float,
    safeTop: Float,
    safeBottom: Float,
    gap: Float,
): ReactionPickerPlacement {
    val above = rowTop - gap - barHeight
    val below = rowBottom + gap
    var barTop = when {
        above >= safeTop -> above
        below + barHeight + gap + menuHeight <= safeBottom -> below
        else -> safeTop
    }
    val menuTop = minOf(
        maxOf(rowBottom, barTop + barHeight) + gap,
        safeBottom - menuHeight,
    )
    barTop = minOf(barTop, menuTop - gap - barHeight).coerceAtLeast(safeTop)
    return ReactionPickerPlacement(barTop, menuTop)
}
