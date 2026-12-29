package com.bitchat.android.geohash

internal object GeohashNostrPrivacyPolicy {
    fun livePresenceTargets(
        availableChannels: Collection<GeohashChannel>,
        liveLocationEnabled: Boolean,
    ): Set<String> {
        if (!liveLocationEnabled) return emptySet()
        return availableChannels
            .asSequence()
            .filter { it.level.precision <= GeohashChannelLevel.CITY.precision }
            .map { it.geohash }
            .toSet()
    }

    fun samplingTargets(
        liveLocationGeohashes: Collection<String>,
        userSelectedGeohashes: Collection<String>,
        liveLocationEnabled: Boolean,
    ): Set<String> = buildSet {
        addAll(userSelectedGeohashes)
        if (liveLocationEnabled) addAll(liveLocationGeohashes)
    }

    /**
     * Passive channel sampling never reveals building-level precision. Explicit bookmarks remain
     * eligible because saving one is an intentional user action.
     */
    fun geohashesForSampling(
        availableChannels: List<GeohashChannel>,
        bookmarks: Collection<String>,
    ): List<String> = buildSet {
        availableChannels
            .filter { it.level != GeohashChannelLevel.BUILDING }
            .mapTo(this) { it.geohash }
        addAll(bookmarks)
    }.toList()
}
