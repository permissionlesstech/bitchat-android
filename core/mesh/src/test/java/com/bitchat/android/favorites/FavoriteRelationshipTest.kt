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

    @Test
    fun `signed mesh favorite control matches bitchat-invite-v1 golden vector and rejects tampering`() {
        val noiseKey = ByteArray(32) { 0x11 }
        val signingKey = ByteArray(32) { 0x22 }
        assertEquals(
            "3ada5f6a1675850b70b6e19c6381710858802ff6ec917c4b2684e1048de033bf",
            FavoriteControlMessage.bindingDigest(noiseKey, signingKey)
                .joinToString("") { "%02x".format(it) }
        )

        // BIP-340 official vector 0: private key 3 -> x-only pubkey f9308a...
        val privHex = "0000000000000000000000000000000000000000000000000000000000000003"
        val pubHex = "f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9"
        val npub = requireNotNull(com.bitchat.android.services.ContactIdentityResolver.npubFromHex(pubHex))
        assertTrue(
            com.bitchat.android.nostr.NostrCrypto.schnorrVerify(
                ByteArray(32),
                "e907831f80848d1069a5371b402410364bdf1c5f8307b0084c55f1ce2dca8215" +
                    "25f66a4a85ea8b71e482a74f382d2ce5ebeee8fdb2172f477df4900d310536c0",
                pubHex
            )
        )

        val encoded = FavoriteControlMessage.encodeSigned(
            isFavorite = true,
            npub = npub,
            privateKeyHex = privHex,
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey
        )
        val parsed = requireNotNull(FavoriteControlMessage.parse(encoded))
        assertTrue(parsed.isFavorite)
        assertEquals(npub, parsed.npub)
        assertTrue(parsed.verifyMeshBinding(noiseKey, signingKey))
        assertTrue(parsed.verifyMeshBinding(noiseKey, null))

        // Trailing extension tokens (e.g. iOS :ed25519=...) and extra colons leave parts[4] intact;
        // non-marker messages and malformed prefixes return null without splitting.
        val withTrailing = requireNotNull(FavoriteControlMessage.parse("$encoded:ed25519=ext:extra:colons"))
        assertTrue(withTrailing.verifyMeshBinding(noiseKey, signingKey))
        org.junit.Assert.assertNull(FavoriteControlMessage.parse("[FAVORITED]junk:$npub"))
        org.junit.Assert.assertNull(FavoriteControlMessage.parse(":".repeat(1000)))

        // Rejects mismatched Noise key, mismatched/malformed signing key, bare npub, and [UNFAVORITED].
        assertFalse(parsed.verifyMeshBinding(ByteArray(32) { 0x33 }, signingKey))
        assertFalse(parsed.verifyMeshBinding(noiseKey, ByteArray(32) { 0x44 }))
        assertFalse(parsed.verifyMeshBinding(noiseKey, ByteArray(16) { 0x22 }))
        val bare = requireNotNull(FavoriteControlMessage.parse("[FAVORITED]:$npub"))
        assertFalse(bare.verifyMeshBinding(noiseKey, signingKey))
        val unfav = requireNotNull(
            FavoriteControlMessage.parse(
                FavoriteControlMessage.encodeSigned(false, npub, privHex, noiseKey, signingKey)
            )
        )
        assertFalse(unfav.isFavorite)
        assertFalse(unfav.verifyMeshBinding(noiseKey, signingKey))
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
