package com.bitchat.android.nostr.placefeed

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceFeedOrganizerTest {

    private fun post(
        id: String,
        pubkey: String = "a".repeat(64),
        content: String = "Synthetic note $id",
        createdAt: Long = 1_000L,
        nickname: String? = "maple",
        pow: Int = 0,
        teleported: Boolean = false,
        urgent: Boolean = false
    ) = PlaceFeedPost(
        id = id,
        pubkey = pubkey,
        content = content,
        createdAtSeconds = createdAt,
        nickname = nickname,
        geohash = "u4pruydq",
        isUrgent = urgent,
        powDifficulty = pow,
        isTeleported = teleported
    )

    @Test
    fun latestSortPlacesUrgentFirstThenNewestDescendingThenIdAscending() {
        val p1 = post(id = "b", createdAt = 100)
        val p2 = post(id = "a", createdAt = 200)
        val p3 = post(id = "c", createdAt = 200)
        val p4 = post(id = "d", createdAt = 50, urgent = true)

        val result = PlaceFeedOrganizer.organize(
            posts = listOf(p1, p2, p3, p4),
            sort = PlaceFeedSort.LATEST,
            filter = PlaceFeedFilter.ALL
        )
        assertEquals(listOf("d", "a", "c", "b"), result.map { it.id })
    }

    @Test
    fun topSortRanksByRepliesReactionsAndPoWBonus() {
        val quiet = post(id = "quiet", createdAt = 300)
        val reacted = post(id = "reacted", createdAt = 200) // 2 reactions = 4 pts
        val discussed = post(id = "discussed", createdAt = 100, pow = 12) // 1 reply (3) + PoW (2) = 5 pts

        val result = PlaceFeedOrganizer.organize(
            posts = listOf(quiet, reacted, discussed),
            sort = PlaceFeedSort.TOP,
            filter = PlaceFeedFilter.ALL,
            replyCount = { if (it == "discussed") 1 else 0 },
            reactionCount = { if (it == "reacted") 2 else 0 }
        )
        assertEquals(listOf("discussed", "reacted", "quiet"), result.map { it.id })
    }

    @Test
    fun filtersSupportOnSitePoWTrustedSearchAndBlockedPubkeys() {
        val pubA = "1".repeat(64)
        val pubB = "2".repeat(64)
        val pubBlocked = "3".repeat(64)

        val localPow = post(id = "1", pubkey = pubA, content = "Bike trail open", pow = 10, teleported = false, nickname = "maple")
        val remoteTrusted = post(id = "2", pubkey = pubB, content = "Ferry schedule updated", pow = 0, teleported = true, nickname = "cedar")
        val blocked = post(id = "3", pubkey = pubBlocked, content = "Bike trail spam", pow = 16, teleported = false, nickname = "birch")

        val all = listOf(localPow, remoteTrusted, blocked)

        assertEquals(
            listOf("1"),
            PlaceFeedOrganizer.organize(all, PlaceFeedSort.LATEST, PlaceFeedFilter.LOCAL_ONLY, blockedPubkeys = setOf(pubBlocked.uppercase())).map { it.id }
        )
        assertEquals(
            listOf("1"),
            PlaceFeedOrganizer.organize(all, PlaceFeedSort.LATEST, PlaceFeedFilter.VERIFIED_POW, blockedPubkeys = setOf(pubBlocked)).map { it.id }
        )
        assertEquals(
            listOf("2"),
            PlaceFeedOrganizer.organize(all, PlaceFeedSort.LATEST, PlaceFeedFilter.TRUSTED, isTrusted = { it.pubkey == pubB }).map { it.id }
        )
        assertEquals(
            listOf("2"),
            PlaceFeedOrganizer.organize(all, PlaceFeedSort.LATEST, PlaceFeedFilter.ALL, query = "cedar").map { it.id }
        )
        assertEquals(
            listOf("1"),
            PlaceFeedOrganizer.organize(all, PlaceFeedSort.LATEST, PlaceFeedFilter.ALL, query = "BIKE", blockedPubkeys = setOf(pubBlocked)).map { it.id }
        )
    }
}
