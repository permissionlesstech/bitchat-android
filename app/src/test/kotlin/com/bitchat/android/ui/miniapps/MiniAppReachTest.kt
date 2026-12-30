package com.bitchat.android.ui.miniapps

import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.ConversationPerson
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniAppReachTest {
    private fun person(isConnected: Boolean = false, hasNostrFallback: Boolean = false) = ConversationPerson(
        conversationID = PEER,
        meshPeerID = PEER.takeIf { isConnected },
        fingerprint = null,
        name = "alice",
        title = "alice",
        identity = PeerIdentity.mesh(PEER),
        isNostrPeer = false,
        isLocationContact = false,
        isStandardNostrContact = false,
        acceptsMedia = true,
        isConnected = isConnected,
        isDirect = isConnected,
        isWifiAware = false,
        isReachedOverNostr = false,
        hasNostrFallback = hasNostrFallback,
        sessionState = null,
        isFavorite = hasNostrFallback,
        theyFavoritedUs = hasNostrFallback,
        isVerified = false
    )

    @Test
    fun `someone who is not on the mesh and no favorite is out of reach`() {
        assertTrue(isOutOfReach(PEER, person(), isNostrConnected = true))
    }

    @Test
    fun `a mutual favorite is in reach while the internet works`() {
        assertFalse(isOutOfReach(PEER, person(hasNostrFallback = true), isNostrConnected = true))
        assertTrue(isOutOfReach(PEER, person(hasNostrFallback = true), isNostrConnected = false))
    }

    @Test
    fun `someone on the mesh is in reach`() {
        assertFalse(isOutOfReach(PEER, person(isConnected = true), isNostrConnected = false))
    }

    private companion object {
        const val PEER = "0011223344556677"
    }
}
