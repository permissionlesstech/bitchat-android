package com.bitchat.android.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class FavoriteRelationshipTest {

    @Test
    fun `first inbound favorite creates a received relationship`() {
        val noiseKey = ByteArray(32) { it.toByte() }

        val relationship = null.withPeerFavoritedUs(
            noisePublicKey = noiseKey,
            theyFavoritedUs = true,
            now = Date(123L)
        )

        assertFalse(relationship.isFavorite)
        assertTrue(relationship.theyFavoritedUs)
        assertTrue(relationship.peerNoisePublicKey.contentEquals(noiseKey))
    }

    @Test
    fun `inbound favorite preserves our existing favorite`() {
        val noiseKey = ByteArray(32) { it.toByte() }
        val existing = FavoriteRelationship(
            peerNoisePublicKey = noiseKey,
            peerNostrPublicKey = null,
            peerNickname = "peer",
            isFavorite = true,
            theyFavoritedUs = false,
            favoritedAt = Date(10L),
            lastUpdated = Date(20L)
        )

        val relationship = existing.withPeerFavoritedUs(
            noisePublicKey = noiseKey,
            theyFavoritedUs = true,
            now = Date(30L)
        )

        assertTrue(relationship.isFavorite)
        assertTrue(relationship.theyFavoritedUs)
        assertTrue(relationship.isMutual)
    }

    @Test
    fun `repeated inbound favorite is not a change`() {
        val mutual = relationship(isFavorite = true, theyFavoritedUs = true)

        assertFalse(mutual.changesPeerFavoritedUs(theyFavoritedUs = true))
        assertTrue(mutual.changesPeerFavoritedUs(theyFavoritedUs = false))
    }

    @Test
    fun `unfavorite from an unknown peer is not a change`() {
        assertFalse(null.changesPeerFavoritedUs(theyFavoritedUs = false))
        assertTrue(null.changesPeerFavoritedUs(theyFavoritedUs = true))
    }

    @Test
    fun `favorite notice explains what the peer choice means for us`() {
        val favorited = FavoriteControlMessage(isFavorite = true, npub = null)
        val unfavorited = FavoriteControlMessage(isFavorite = false, npub = null)

        assertEquals(
            "peer favorited you — mutual! You can continue DMs via Nostr when out of mesh.",
            favorited.notice("peer", weFavoriteThem = true)
        )
        assertEquals(
            "peer favorited you — favorite back to continue DMs later.",
            favorited.notice("peer", weFavoriteThem = false)
        )
        assertEquals(
            "peer unfavorited you. DMs over Nostr will pause unless you both favorite again.",
            unfavorited.notice("peer", weFavoriteThem = true)
        )
    }

    private fun relationship(isFavorite: Boolean, theyFavoritedUs: Boolean) = FavoriteRelationship(
        peerNoisePublicKey = ByteArray(32) { it.toByte() },
        peerNostrPublicKey = null,
        peerNickname = "peer",
        isFavorite = isFavorite,
        theyFavoritedUs = theyFavoritedUs,
        favoritedAt = Date(10L),
        lastUpdated = Date(20L)
    )
}
