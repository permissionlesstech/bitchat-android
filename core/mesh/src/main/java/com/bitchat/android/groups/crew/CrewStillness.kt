package com.bitchat.android.groups.crew

/**
 * Tells from the fixes of a live share whether we stay in one place, so that the location is read
 * less often there. Used by one coroutine at a time.
 */
internal class CrewStillness {
    private var anchor: CrewFix? = null

    var isStill = false
        private set

    /** Takes a new [fix], and returns whether we are still in the same place. */
    fun update(fix: CrewFix): Boolean {
        val from = anchor
        if (from == null || hasLeft(from, fix)) {
            anchor = fix
            isStill = false
        } else if (fix.elapsedRealtimeMs - from.elapsedRealtimeMs >= STILL_AFTER_MS) {
            isStill = true
        }
        return isStill
    }

    /** Vague fixes, as indoors, scatter by about their accuracy without anyone moving. */
    private fun hasLeft(from: CrewFix, fix: CrewFix): Boolean {
        val meters = CrewGeo.relativeVector(from.latitude, from.longitude, fix.latitude, fix.longitude).distanceMeters
        return meters > maxOf(STILL_RADIUS_METERS, vagueness(from), vagueness(fix))
    }

    private fun vagueness(fix: CrewFix): Double =
        fix.accuracyMeters.takeIf { it.isFinite() }?.toDouble()?.coerceAtMost(MAX_VAGUENESS_METERS) ?: 0.0

    companion object {
        /** How long we must have stayed before the location is read less often. */
        const val STILL_AFTER_MS = 3 * 60_000L
        const val STILL_RADIUS_METERS = 30.0

        /** A very vague fix must not hide that we have left. */
        const val MAX_VAGUENESS_METERS = 100.0
    }
}
