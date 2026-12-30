package com.bitchat.android.ui

import com.bitchat.android.ui.message.channelForGeohash
import com.bitchat.android.ui.message.normalizeMessageUrl
import com.bitchat.android.geohash.GeohashChannelLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageInteractionUtilsTest {
    @Test
    fun `URL normalization preserves explicit HTTP schemes`() {
        assertEquals("http://example.com", normalizeMessageUrl("http://example.com"))
        assertEquals("HTTPS://example.com", normalizeMessageUrl("HTTPS://example.com"))
    }

    @Test
    fun `URL normalization defaults bare URLs to HTTPS`() {
        assertEquals("https://example.com", normalizeMessageUrl("example.com"))
    }

    @Test
    fun `geohash channel precision matches navigation levels`() {
        val expectedLevels = mapOf(
            "9q" to GeohashChannelLevel.REGION,
            "9q8" to GeohashChannelLevel.PROVINCE,
            "9q8y" to GeohashChannelLevel.PROVINCE,
            "9q8yy" to GeohashChannelLevel.CITY,
            "9q8yyk" to GeohashChannelLevel.NEIGHBORHOOD,
            "9q8yyk8" to GeohashChannelLevel.BLOCK,
        )

        expectedLevels.forEach { (geohash, level) ->
            assertEquals(level, channelForGeohash(geohash).level)
        }
    }

    @Test
    fun `geohash channel normalizes casing`() {
        assertEquals("9q8yy", channelForGeohash("9Q8YY").geohash)
    }
}
