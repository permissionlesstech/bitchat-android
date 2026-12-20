package com.bitchat.android.ui

import com.bitchat.android.geohash.GeohashChannelLevel
import java.util.Locale
import kotlin.math.pow

internal fun geohashLevelForLength(length: Int): GeohashChannelLevel = when (length) {
    in 0..2 -> GeohashChannelLevel.REGION
    in 3..4 -> GeohashChannelLevel.PROVINCE
    5 -> GeohashChannelLevel.CITY
    6 -> GeohashChannelLevel.NEIGHBORHOOD
    7 -> GeohashChannelLevel.BLOCK
    else -> GeohashChannelLevel.BUILDING
}

internal fun geohashMaxCoverageMeters(precision: Int): Double = when (precision) {
    2 -> 1_250_000.0
    3 -> 156_000.0
    4 -> 39_100.0
    5 -> 4_890.0
    6 -> 1_220.0
    7 -> 153.0
    8 -> 38.2
    9 -> 4.77
    10 -> 1.19
    else -> if (precision <= 1) 5_000_000.0 else 1.19 * 0.25.pow((precision - 10).toDouble())
}

internal fun formatGeohashCoverage(
    precision: Int,
    preferMetersBelowKm: Boolean = false
): String {
    val maxMeters = geohashMaxCoverageMeters(precision)
    val km = maxMeters / 1000.0
    if (preferMetersBelowKm) {
        return when {
            km >= 100 -> "~${String.format(Locale.US, "%.0f", km)} km"
            km >= 1 -> "~${String.format(Locale.US, "%.1f", km)} km"
            else -> "~${String.format(Locale.US, "%.0f", maxMeters)} m"
        }
    }
    val formatted = if (km >= 100) String.format("%.0f", km) else String.format("%.1f", km)
    return "~$formatted km"
}
