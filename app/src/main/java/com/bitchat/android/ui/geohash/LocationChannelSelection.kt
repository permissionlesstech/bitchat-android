package com.bitchat.android.ui.geohash

import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel

internal fun isChannelSelected(channel: GeohashChannel, selectedChannel: ChannelID?): Boolean {
    return when (selectedChannel) {
        is ChannelID.Location -> selectedChannel.channel == channel
        else -> false
    }
}

/**
 * Returns the active location channel when it has no row in the nearby-channel list.
 *
 * This commonly happens after teleporting to a remote geohash. Keeping the selected channel in the
 * main channel card makes its selection and bookmark action available even before it is bookmarked.
 */
internal fun selectedLocationChannelOutsideNearby(
    selectedChannel: ChannelID?,
    nearbyChannels: List<GeohashChannel>
): GeohashChannel? {
    val selected = (selectedChannel as? ChannelID.Location)?.channel ?: return null
    return selected.takeUnless { active ->
        nearbyChannels.any { nearby ->
            nearby.geohash.equals(active.geohash, ignoreCase = true)
        }
    }
}

/** The bookmarks that no other section of the channel list already shows. */
internal fun bookmarksShownSeparately(
    bookmarks: List<String>,
    nearby: List<GeohashChannel>,
    teleported: GeohashChannel?
): List<String> {
    val shown = (nearby + listOfNotNull(teleported)).mapTo(mutableSetOf()) { it.geohash.lowercase() }
    return bookmarks.filterNot { it.lowercase() in shown }
}

private fun validateGeohash(geohash: String): Boolean =
    com.bitchat.android.geohash.Geohash.isValidLowercase(geohash)

internal fun channelForManualGeohash(value: String): GeohashChannel? {
    val normalized = value.trim().lowercase().replace("#", "")
    if (!validateGeohash(normalized)) return null
    return GeohashChannel(
        level = geohashLevelForLength(normalized.length),
        geohash = normalized
    )
}
