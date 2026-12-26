package com.bitchat.android.invite

import com.bitchat.android.geohash.Geohash
import java.util.Locale

/**
 * Plain-text location-channel invites and `bitchat://geohash/<geohash>` deep-link parsing,
 * matching iOS `ChannelShare`.
 *
 * Includes both official store URLs directly so recipients on either iOS or Android can install
 * even on networks where `bitchat.free` is blocked, without generating HTTP link-preview traffic
 * to `bitchat.free`.
 */
object ChannelShare {
    const val APP_STORE_URL = "https://apps.apple.com/us/app/bitchat-mesh/id6748219622"
    const val PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=com.bitchat.droid"
    const val PRECISION_WARNING_MINIMUM_LENGTH = 6

    private const val DEFAULT_FORMAT =
        "Join the #%1\$s channel on bitchat: bitchat://geohash/%1\$s — new to bitchat? " +
            "Get it at %2\$s / %3\$s then type #%1\$s under location channels."

    fun shouldWarn(forGeohash: String): Boolean =
        forGeohash.trim().length >= PRECISION_WARNING_MINIMUM_LENGTH

    /**
     * Formats with [Locale.ROOT] so RTL locales never inject BiDi isolate characters
     * (`U+2068…U+2069`) around `%1$s`, `%2$s`, or `%3$s`, keeping all three URLs intact.
     */
    fun payload(forGeohash: String, format: String = DEFAULT_FORMAT): String =
        String.format(
            Locale.ROOT,
            format,
            forGeohash.trim().lowercase(Locale.ROOT),
            APP_STORE_URL,
            PLAY_STORE_URL
        )

    /**
     * Extracts and validates `<geohash>` from `bitchat://geohash/<geohash>`.
     * Rejects other schemes/hosts, empty or multi-segment paths, and invalid base32 geohashes.
     */
    fun parseGeohashDeepLink(rawUri: String): String? {
        val trimmed = rawUri.trim()
        val schemeSep = trimmed.indexOf("://")
        if (schemeSep <= 0) return null
        val scheme = trimmed.substring(0, schemeSep).lowercase(Locale.ROOT)
        if (scheme != "bitchat") return null

        val afterScheme = trimmed.substring(schemeSep + 3)
            .substringBefore('#')
            .substringBefore('?')
        val slashIndex = afterScheme.indexOf('/')
        if (slashIndex <= 0) return null

        val host = afterScheme.substring(0, slashIndex).lowercase(Locale.ROOT)
        if (host != "geohash") return null

        val rawPath = afterScheme.substring(slashIndex + 1).trim('/')
        if (rawPath.isEmpty() || rawPath.contains('/')) return null

        val normalized = rawPath.lowercase(Locale.ROOT)
        return normalized.takeIf(Geohash::isValidLowercase)
    }
}
