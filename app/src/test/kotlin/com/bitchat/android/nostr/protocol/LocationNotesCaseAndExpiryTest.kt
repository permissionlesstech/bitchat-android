package com.bitchat.android.nostr.protocol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Client-side Nostr subscription filtering tolerates case on geohash `g` tags so
 * events carrying uppercase geohashes or `G` tags reach Place Feed and geohash
 * handlers, while all other Nostr tag filters retain exact case matching.
 */
class LocationNotesCaseAndExpiryTest {
    // Arbitrary synthetic geohashes, never obtained from a device or location.

    private fun event(tags: List<List<String>>, kind: Int = NostrKind.TEXT_NOTE) = NostrEvent(
        id = "b".repeat(64),
        pubkey = "a".repeat(64),
        createdAt = 1_700_000_000,
        kind = kind,
        tags = tags,
        content = "hi"
    )

    @Test
    fun `an uppercase geohash tag passes the subscription filter`() {
        val feedFilter = NostrFilter.placeFeedNotes(geohashes = listOf("00bcdef"))
        val chatFilter = NostrFilter.geohashMessages(geohash = "00bcdef")

        assertTrue(feedFilter.matches(event(listOf(listOf("g", "00bcdef")))))
        assertTrue(feedFilter.matches(event(listOf(listOf("G", "00BCDEF")))))
        assertTrue(chatFilter.matches(event(listOf(listOf("g", "00BCDEF")), kind = NostrKind.EPHEMERAL_EVENT)))
        assertTrue(chatFilter.matches(event(listOf(listOf("G", "00bcdef")), kind = NostrKind.EPHEMERAL_EVENT)))
    }

    @Test
    fun `a different geohash is still rejected`() {
        val filter = NostrFilter.placeFeedNotes(geohashes = listOf("00bcdef"))

        assertFalse(filter.matches(event(listOf(listOf("g", "00bcdeg")))))
        assertFalse(filter.matches(event(listOf(listOf("g")))))
    }

    @Test
    fun `non-geohash tag names and values retain exact matching`() {
        val filter = NostrFilter(tagFilters = mapOf("d" to listOf("SyntheticAddress")))
        assertTrue(filter.matches(event(listOf(listOf("d", "SyntheticAddress")))))
        assertFalse(filter.matches(event(listOf(listOf("D", "SyntheticAddress")))))
        assertFalse(filter.matches(event(listOf(listOf("d", "syntheticaddress")))))
        val recipient = "a".repeat(64)
        assertFalse(NostrFilter(tagFilters = mapOf("p" to listOf(recipient)))
            .matches(event(listOf(listOf("P", recipient)))))
    }
}
