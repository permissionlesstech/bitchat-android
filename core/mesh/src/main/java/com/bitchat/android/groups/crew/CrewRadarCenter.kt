package com.bitchat.android.groups.crew

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** What the crew radar is centred on, and so what its distances are measured from. */
sealed interface CrewRadarCenter {
    val latitude: Double
    val longitude: Double

    /** The way from here to [location]. */
    fun vectorTo(location: CrewLocationBeacon): CrewRelativeVector =
        CrewGeo.relativeVector(latitude, longitude, location.latitude, location.longitude)

    /**
     * Us: our own last pin while we share, otherwise our position read on this device only
     * ([isShared] false), which is never sent.
     */
    data class Self(val location: CrewLocationBeacon, val isShared: Boolean) : CrewRadarCenter {
        override val latitude get() = location.latitude
        override val longitude get() = location.longitude
    }

    /** A member, while we have no position of our own. */
    data class Member(val pin: CrewMemberPin, val location: CrewLocationBeacon) : CrewRadarCenter {
        override val latitude get() = location.latitude
        override val longitude get() = location.longitude
    }

    /** The middle of the located members, while we have no position of our own. */
    data class Middle(override val latitude: Double, override val longitude: Double) : CrewRadarCenter

    companion object {
        /**
         * Our own pin first, then our position on this device. Without either: whoever asked
         * for help, SOS before Need help and then the latest; otherwise a lone located member,
         * or the middle of all of them. Null when no one is located.
         */
        fun choose(
            myFingerprint: String,
            pins: List<CrewMemberPin>,
            localPosition: CrewLocationBeacon?
        ): CrewRadarCenter? {
            pins.firstOrNull { it.fingerprint == myFingerprint }?.location?.value
                ?.let { return Self(it, isShared = true) }
            localPosition?.let { return Self(it, isShared = false) }

            val others = pins.filter { it.fingerprint != myFingerprint && it.place != null }
            if (others.isEmpty()) return null
            // Whoever is live comes before those who were only seen a while ago.
            val located = others.filter { it.location != null }.ifEmpty { others }
            val urgent = others
                .filter { it.checkIn?.value?.status?.isUrgent == true }
                .sortedWith(
                    compareByDescending<CrewMemberPin> { it.checkIn?.value?.status == CrewCheckInStatus.SOS }
                        .thenByDescending { it.checkIn?.sentAtMs }
                        .thenBy { it.fingerprint }
                )
                .firstOrNull()
            if (urgent != null) return Member(urgent, urgent.place!!)
            if (located.size == 1) return Member(located[0], located[0].place!!)
            return middleOf(located.map { it.place!! })
                ?: located.minBy { it.fingerprint }.let { Member(it, it.place!!) }
        }

        /** The middle on the sphere, so that it also works across the antimeridian. */
        private fun middleOf(locations: List<CrewLocationBeacon>): Middle? {
            var x = 0.0
            var y = 0.0
            var z = 0.0
            locations.forEach {
                val lat = Math.toRadians(it.latitude)
                val lon = Math.toRadians(it.longitude)
                x += cos(lat) * cos(lon)
                y += cos(lat) * sin(lon)
                z += sin(lat)
            }
            val horizontal = sqrt(x * x + y * y)
            // Spread evenly around the globe: there is no middle.
            if (horizontal < 1e-9 && kotlin.math.abs(z) < 1e-9) return null
            return Middle(Math.toDegrees(atan2(z, horizontal)), Math.toDegrees(atan2(y, x)))
        }
    }
}
