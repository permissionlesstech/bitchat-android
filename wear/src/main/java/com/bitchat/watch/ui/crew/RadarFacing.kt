package com.bitchat.watch.ui.crew

import kotlin.math.abs

/**
 * Tells when the watch turns to point at someone, so that the wrist can feel the way to them.
 *
 * Whoever is pointed at stays so until the watch has clearly turned away: a hand that trembles
 * does not buzz.
 */
internal class RadarFacing {
    private var facing: String? = null

    /**
     * [angles] are the directions to everyone on screen, by ID, 0 being up. Returns whether the
     * watch has just turned to someone else.
     */
    fun update(angles: Map<String, Float>): Boolean {
        val current = facing
        if (current != null && angles[current]?.let(::offTop)?.let { it <= LEAVE_DEGREES } == true) return false
        facing = angles.minByOrNull { offTop(it.value) }?.takeIf { offTop(it.value) <= ENTER_DEGREES }?.key
        return facing != null
    }

    private fun offTop(angle: Float): Float = abs(if (angle > 180f) angle - 360f else angle)

    private companion object {
        const val ENTER_DEGREES = 6f
        const val LEAVE_DEGREES = 18f
    }
}
