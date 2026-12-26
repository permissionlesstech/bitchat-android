package com.bitchat.android.ui.geohash

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.util.RtlBidiHelper

internal fun geohashTitle(geohash: String): String = RtlBidiHelper.isolateLtr("#$geohash")

/** What an area of this size is called. */
@Composable
internal fun levelName(level: GeohashChannelLevel): String = stringResource(
    when (level) {
        GeohashChannelLevel.BUILDING -> R.string.location_level_building
        GeohashChannelLevel.BLOCK -> R.string.location_level_block
        GeohashChannelLevel.NEIGHBORHOOD -> R.string.location_level_neighborhood
        GeohashChannelLevel.CITY -> R.string.location_level_city
        GeohashChannelLevel.PROVINCE -> R.string.location_level_province
        GeohashChannelLevel.REGION -> R.string.location_level_region
    }
)
