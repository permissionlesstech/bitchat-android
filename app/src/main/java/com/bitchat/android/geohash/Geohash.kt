package com.bitchat.android.geohash

/**
 * Lightweight Geohash encoder used for Location Channels.
 * Encodes latitude/longitude to base32 geohash with a fixed precision.
 * 
 * Port of iOS implementation for 100% compatibility
 */
object Geohash {
    
    const val MAX_LENGTH = 12
    private val base32Chars = "0123456789bcdefghjkmnpqrstuvwxyz".toCharArray()
    private val charToValue: Map<Char, Int> = base32Chars.withIndex().associate { it.value to it.index }

    /** True when [ch] is a lowercase base32 geohash character. */
    fun isValidChar(ch: Char): Boolean = charToValue.containsKey(ch)

    /** True when [value] is 1..[maxLength] lowercase base32 geohash characters. */
    fun isValidLowercase(value: String, maxLength: Int = MAX_LENGTH): Boolean =
        value.length in 1..maxLength && value.all(::isValidChar)

    /** Trims, lowercases, and validates length 1..[maxLength] against the base32 geohash alphabet. */
    fun canonicalize(raw: String?, maxLength: Int = MAX_LENGTH): String? {
        val candidate = raw?.trim()?.lowercase() ?: return null
        return candidate.takeIf { isValidLowercase(it, maxLength) }
    }

    data class Bounds(val latMin: Double, val latMax: Double, val lonMin: Double, val lonMax: Double)

    /**
     * Encodes the provided coordinates into a geohash string.
     * @param latitude Latitude in degrees (-90...90)
     * @param longitude Longitude in degrees (-180...180)
     * @param precision Number of geohash characters (2-12 typical). Values <= 0 return an empty string.
     * @return Base32 geohash string of length `precision`.
     */
    fun encode(latitude: Double, longitude: Double, precision: Int): String {
        if (precision <= 0) return ""

        var latInterval = -90.0 to 90.0
        var lonInterval = -180.0 to 180.0

        var isEven = true
        var bit = 0
        var ch = 0
        val geohash = StringBuilder()

        val lat = latitude.coerceIn(-90.0, 90.0)
        val lon = longitude.coerceIn(-180.0, 180.0)

        while (geohash.length < precision) {
            if (isEven) {
                val mid = (lonInterval.first + lonInterval.second) / 2
                if (lon >= mid) {
                    ch = ch or (1 shl (4 - bit))
                    lonInterval = mid to lonInterval.second
                } else {
                    lonInterval = lonInterval.first to mid
                }
            } else {
                val mid = (latInterval.first + latInterval.second) / 2
                if (lat >= mid) {
                    ch = ch or (1 shl (4 - bit))
                    latInterval = mid to latInterval.second
                } else {
                    latInterval = latInterval.first to mid
                }
            }

            isEven = !isEven
            if (bit < 4) {
                bit += 1
            } else {
                geohash.append(base32Chars[ch])
                bit = 0
                ch = 0
            }
        }

        return geohash.toString()
    }

    /**
     * True when every character of [geohash] is a base32 geohash digit and the
     * string is non-empty, i.e. when it names an actual cell.
     */
    fun isValid(geohash: String): Boolean =
        geohash.isNotEmpty() && geohash.lowercase().all { charToValue.containsKey(it) }

    /**
     * Decodes a geohash string to the center latitude/longitude of its cell.
     * @return Pair(latitude, longitude)
     */
    fun decodeToCenter(geohash: String): Pair<Double, Double> {
        val b = decodeToBounds(geohash)
        val latCenter = (b.latMin + b.latMax) / 2
        val lonCenter = (b.lonMin + b.lonMax) / 2
        return latCenter to lonCenter
    }

    /**
     * Decodes a geohash string to the center latitude/longitude of its cell, or
     * null when the string does not name a cell.
     *
     * Prefer this over [decodeToCenter] wherever the string can come from
     * outside: an empty or malformed geohash decodes to the (0, 0) box, and
     * (0, 0) is a real place in the Gulf of Guinea, so a caller that cannot
     * tell the two apart silently acts on a location the user never chose.
     */
    fun decodeToCenterOrNull(geohash: String): Pair<Double, Double>? =
        if (isValid(geohash)) decodeToCenter(geohash) else null

    /**
     * Decodes a geohash string to a bounding box, or null when the string does
     * not name a cell.  See [decodeToCenterOrNull].
     */
    fun decodeToBoundsOrNull(geohash: String): Bounds? =
        if (isValid(geohash)) decodeToBounds(geohash) else null

    /**
     * Decodes a geohash string to bounding box (lat/lon min/max).
     *
     * An empty or malformed geohash yields the degenerate box at (0, 0); use
     * [decodeToBoundsOrNull] when that has to be distinguishable from a real
     * cell there.
     */
    fun decodeToBounds(geohash: String): Bounds {
        if (geohash.isEmpty()) return Bounds(0.0, 0.0, 0.0, 0.0)

        var latInterval = -90.0 to 90.0
        var lonInterval = -180.0 to 180.0
        var isEven = true

        geohash.lowercase().forEach { ch ->
            val cd = charToValue[ch] ?: return Bounds(0.0, 0.0, 0.0, 0.0)
            for (mask in intArrayOf(16, 8, 4, 2, 1)) {
                if (isEven) {
                    val mid = (lonInterval.first + lonInterval.second) / 2
                    if ((cd and mask) != 0) {
                        lonInterval = mid to lonInterval.second
                    } else {
                        lonInterval = lonInterval.first to mid
                    }
                } else {
                    val mid = (latInterval.first + latInterval.second) / 2
                    if ((cd and mask) != 0) {
                        latInterval = mid to latInterval.second
                    } else {
                        latInterval = latInterval.first to mid
                    }
                }
                isEven = !isEven
            }
        }
        return Bounds(
            latMin = minOf(latInterval.first, latInterval.second),
            latMax = maxOf(latInterval.first, latInterval.second),
            lonMin = minOf(lonInterval.first, lonInterval.second),
            lonMax = maxOf(lonInterval.first, lonInterval.second)
        )
    }

    /**
     * Returns the 8 neighboring geohash cells at the same precision as the input.
     * Neighbors include N, NE, E, SE, S, SW, W, NW, even when crossing parent cell boundaries.
     */
    fun neighborsSamePrecision(geohash: String): Set<String> {
        if (geohash.isEmpty()) return emptySet()
        val p = geohash.length
        val b = decodeToBounds(geohash)
        val dLat = b.latMax - b.latMin
        val dLon = b.lonMax - b.lonMin

        fun wrapLon(lon: Double): Double {
            var x = lon
            while (x > 180.0) x -= 360.0
            while (x < -180.0) x += 360.0
            return x
        }

        val neighbors = mutableSetOf<String>()
        for (dy in -1..1) {
            for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue // skip center
                val centerLat = (b.latMin + b.latMax) / 2 + dy * dLat
                val rawLonCenter = (b.lonMin + b.lonMax) / 2 + dx * dLon
                val centerLon = wrapLon(rawLonCenter)
                val enc = encode(centerLat.coerceIn(-90.0, 90.0), centerLon, p)
                if (enc.isNotEmpty() && enc != geohash) neighbors.add(enc)
            }
        }
        return neighbors
    }
}
