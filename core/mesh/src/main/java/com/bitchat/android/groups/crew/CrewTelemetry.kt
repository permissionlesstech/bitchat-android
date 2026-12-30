package com.bitchat.android.groups.crew

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

/**
 * A Crew Mode location pin: field `0x0A` inside an encrypted group message, 15 bytes on the wire.
 *
 * Coordinates are kept in microdegrees, exactly as they travel, so a pin survives a round trip
 * unchanged. Only the author's telemetry signature (field `0x0C`) makes a pin count.
 */
data class CrewLocationBeacon(
    val latitudeMicrodegrees: Int,
    val longitudeMicrodegrees: Int,
    /** Radius of the fix in meters, `0..65535`. */
    val accuracyMeters: Int,
    /** Compass heading in degrees, `0..359`, or null when unknown. */
    val headingDegrees: Int?,
    /** Battery charge in percent, `0..100`, or null when unknown. */
    val batteryPercent: Int?,
    /** How long receivers keep the pin, at least [MIN_TTL_SECONDS]. */
    val ttlSeconds: Int
) {
    val latitude: Double get() = latitudeMicrodegrees / MICRODEGREES
    val longitude: Double get() = longitudeMicrodegrees / MICRODEGREES

    fun encode(): ByteArray {
        val heading = headingDegrees ?: NO_HEADING
        return byteArrayOf(
            (latitudeMicrodegrees ushr 24).toByte(),
            (latitudeMicrodegrees ushr 16).toByte(),
            (latitudeMicrodegrees ushr 8).toByte(),
            latitudeMicrodegrees.toByte(),
            (longitudeMicrodegrees ushr 24).toByte(),
            (longitudeMicrodegrees ushr 16).toByte(),
            (longitudeMicrodegrees ushr 8).toByte(),
            longitudeMicrodegrees.toByte(),
            (accuracyMeters ushr 8).toByte(),
            accuracyMeters.toByte(),
            (heading ushr 8).toByte(),
            heading.toByte(),
            (batteryPercent ?: NO_BATTERY).toByte(),
            (ttlSeconds ushr 8).toByte(),
            ttlSeconds.toByte()
        )
    }

    companion object {
        const val WIRE_SIZE = 15
        const val DEFAULT_TTL_SECONDS = 1800
        const val MIN_TTL_SECONDS = 60
        private const val MAX_UINT16 = 0xFFFF
        private const val NO_HEADING = 0xFFFF
        private const val NO_BATTERY = 0xFF
        private const val MICRODEGREES = 1_000_000.0
        private const val MAX_LATITUDE_MICRODEGREES = 90_000_000
        private const val MAX_LONGITUDE_MICRODEGREES = 180_000_000

        /**
         * A pin for a fix, with every value brought into range the way iOS does it. Returns null
         * for coordinates that are not numbers.
         */
        fun of(
            latitude: Double,
            longitude: Double,
            accuracyMeters: Int = 15,
            headingDegrees: Int? = null,
            batteryPercent: Int? = null,
            ttlSeconds: Int = DEFAULT_TTL_SECONDS
        ): CrewLocationBeacon? {
            if (!latitude.isFinite() || !longitude.isFinite()) return null
            return CrewLocationBeacon(
                microdegrees(latitude.coerceIn(-90.0, 90.0)),
                microdegrees(longitude.coerceIn(-180.0, 180.0)),
                accuracyMeters.coerceIn(0, MAX_UINT16),
                headingDegrees?.mod(360),
                batteryPercent?.coerceIn(0, 100),
                ttlSeconds.coerceIn(MIN_TTL_SECONDS, MAX_UINT16)
            )
        }

        /** Null unless [data] is exactly one pin with coordinates on the globe. */
        fun decode(data: ByteArray): CrewLocationBeacon? {
            if (data.size != WIRE_SIZE) return null
            fun u8(index: Int) = data[index].toInt() and 0xFF
            fun u16(index: Int) = (u8(index) shl 8) or u8(index + 1)
            fun i32(index: Int) = (u16(index) shl 16) or u16(index + 2)
            val latitude = i32(0)
            val longitude = i32(4)
            if (latitude !in -MAX_LATITUDE_MICRODEGREES..MAX_LATITUDE_MICRODEGREES ||
                longitude !in -MAX_LONGITUDE_MICRODEGREES..MAX_LONGITUDE_MICRODEGREES
            ) {
                return null
            }
            val heading = u16(10).takeIf { it != NO_HEADING }?.mod(360)
            val battery = u8(12).takeIf { it != NO_BATTERY }?.coerceAtMost(100)
            return CrewLocationBeacon(
                latitude,
                longitude,
                u16(8),
                heading,
                battery,
                u16(13).coerceAtLeast(MIN_TTL_SECONDS)
            )
        }

        /** Rounds half away from zero, like Swift's `rounded()`, so both clients agree. */
        private fun microdegrees(degrees: Double): Int {
            val scaled = degrees * MICRODEGREES
            return (sign(scaled) * floor(abs(scaled) + 0.5)).toInt()
        }
    }
}

/** A Crew Mode check-in. The wire values are shared with iOS. */
enum class CrewCheckInStatus(val wireValue: Int, val emoji: String, private val englishText: String) {
    SAFE(0, "✅", "Safe"),
    MOVING(1, "🚶", "On the move"),
    AT_MEETUP(2, "📍", "At meetup"),
    NEED_HELP(3, "⚠️", "Need help"),
    SOS(4, "🆘", "SOS — Need immediate assistance");

    /** Urgent check-ins are confirmed before they go out. */
    val isUrgent: Boolean get() = this == NEED_HELP || this == SOS

    /**
     * The message text, so that clients without Crew Mode still show the check-in. It is the
     * same English text that iOS sends, because it is read by others in whatever language.
     * Buttons and the radar show translatable labels instead.
     */
    fun fallbackText(batteryPercent: Int?): String =
        "$emoji $englishText" + (batteryPercent?.let { " · $it%" } ?: "")

    companion object {
        private val BATTERY_SUFFIX = Regex(" · \\d{1,3}%$")

        fun fromWire(value: Int): CrewCheckInStatus? = entries.firstOrNull { it.wireValue == value }

        /** The check-in that [text] is the [fallbackText] of, or null for any other text. */
        fun ofFallbackText(text: String): CrewCheckInStatus? {
            val withoutBattery = text.replace(BATTERY_SUFFIX, "")
            return entries.firstOrNull { it.fallbackText(null) == withoutBattery }
        }
    }
}

/** Field `0x0B` inside an encrypted group message: status and battery, 2 bytes on the wire. */
data class CrewCheckInPayload(
    val status: CrewCheckInStatus,
    /** Battery charge in percent, `0..100`, or null when unknown. */
    val batteryPercent: Int? = null
) {
    fun encode(): ByteArray = byteArrayOf(
        status.wireValue.toByte(),
        (batteryPercent?.coerceIn(0, 100) ?: NO_BATTERY).toByte()
    )

    companion object {
        const val WIRE_SIZE = 2
        private const val NO_BATTERY = 0xFF

        fun decode(data: ByteArray): CrewCheckInPayload? {
            if (data.size != WIRE_SIZE) return null
            val status = CrewCheckInStatus.fromWire(data[0].toInt() and 0xFF) ?: return null
            val battery = (data[1].toInt() and 0xFF).takeIf { it != NO_BATTERY }?.coerceAtMost(100)
            return CrewCheckInPayload(status, battery)
        }
    }
}

/** What a group message carries for Crew Mode: a pin, a check-in, or both. Never neither. */
data class CrewTelemetry(
    val location: CrewLocationBeacon?,
    val checkIn: CrewCheckInPayload?
) {
    init {
        require(location != null || checkIn != null) { "Crew telemetry needs a pin or a check-in" }
    }

    companion object {
        /** The telemetry for [location] and [checkIn], or null when both are absent. */
        fun of(location: CrewLocationBeacon?, checkIn: CrewCheckInPayload?): CrewTelemetry? =
            if (location == null && checkIn == null) null else CrewTelemetry(location, checkIn)
    }
}
