package com.bitchat.android.favorites

import com.bitchat.android.identity.ContactIdentityResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteControlMessageTest {
    private val sampleNpub = requireNotNull(
        ContactIdentityResolver.npubFromHex("11".repeat(32))
    )

    @Test
    fun `parses two-part and multi-part signed favorite payloads without losing npub`() {
        val plain = FavoriteControlMessage.parse("[FAVORITED]:$sampleNpub")
        assertNotNull(plain)
        assertTrue(plain!!.isFavorite)
        assertEquals(sampleNpub, plain.npub)
        assertFalse(FavoriteControlMessage.hasSignedIdentityBundle("[FAVORITED]:$sampleNpub"))

        val signedBundle = "[FAVORITED]:$sampleNpub:noiseKeyB64:signKeyB64:sigB64:ed25519=edSigB64"
        val parsedSigned = FavoriteControlMessage.parse(signedBundle)
        assertNotNull(parsedSigned)
        assertTrue(parsedSigned!!.isFavorite)
        assertEquals(sampleNpub, parsedSigned.npub)
        assertTrue(FavoriteControlMessage.hasSignedIdentityBundle(signedBundle))
    }

    @Test
    fun `parses unfavorited control and rejects non-control messages`() {
        val unfavorited = FavoriteControlMessage.parse("[UNFAVORITED]:$sampleNpub")
        assertNotNull(unfavorited)
        assertFalse(unfavorited!!.isFavorite)
        assertEquals(sampleNpub, unfavorited.npub)

        val emptyKey = FavoriteControlMessage.parse("[UNFAVORITED]:")
        assertNotNull(emptyKey)
        assertNull(emptyKey!!.npub)

        assertNull(FavoriteControlMessage.parse("hello world"))
    }

    @Test
    fun `a signed bundle proves nothing while no one can check it`() {
        val bundle = "[FAVORITED]:$sampleNpub:noiseKeyB64:signKeyB64:sigB64"
        val sender = ByteArray(32)
        val before = FavoriteControlMessage.acceptanceVerifier
        try {
            FavoriteControlMessage.acceptanceVerifier = null
            assertFalse(FavoriteControlMessage.verifyAcceptanceBundle(bundle, sender))
            FavoriteControlMessage.acceptanceVerifier = { _, _ -> true }
            assertTrue(FavoriteControlMessage.verifyAcceptanceBundle(bundle, sender))
        } finally {
            FavoriteControlMessage.acceptanceVerifier = before
        }
    }
}
