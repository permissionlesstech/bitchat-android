package com.bitchat.android.ui.geohash

import kotlin.math.roundToInt
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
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

/** Roughly how far a cell of this precision reaches: `~5000 km`. */
@Composable
internal fun geohashCoverage(precision: Int): String {
    val meters = geohashMaxCoverageMeters(precision)
    val kilometers = meters / 1000.0
    val distance = if (kilometers >= 1) {
        val digits = if (kilometers >= 100) "%.0f" else "%.1f"
        stringResource(R.string.crew_distance_kilometers, String.format(Locale.US, digits, kilometers))
    } else {
        stringResource(R.string.crew_distance_meters, meters.roundToInt())
    }
    return RtlBidiHelper.isolate("~$distance")
}
