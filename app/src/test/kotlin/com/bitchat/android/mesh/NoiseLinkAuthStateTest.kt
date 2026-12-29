package com.bitchat.android.mesh

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseLinkAuthStateTest {
    private val state = NoiseLinkAuthState(minimumRetryIntervalMs = RETRY_INTERVAL_MS)
    private val currentLinks = mutableSetOf<String>()

    @Test
    fun `fresh direct link revalidates an established session exactly once`() {
        currentLinks += NEW_LINK

        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 0))
        assertFalse(shouldRevalidate(NEW_LINK, nowMs = 1))
        assertFalse(shouldRevalidate(NEW_LINK, nowMs = RETRY_INTERVAL_MS - 1))
    }

    @Test
    fun `link the session authenticated on is never revalidated`() {
        state.markAuthenticated(OLD_LINK, OLD_ADDRESS, PEER)
        currentLinks += OLD_LINK

        assertFalse(shouldRevalidate(OLD_LINK, nowMs = 0))
        assertFalse(shouldRevalidate(OLD_LINK, nowMs = RETRY_INTERVAL_MS * 10))
    }

    @Test
    fun `no revalidation without an established session`() {
        assertFalse(shouldRevalidate(NEW_LINK, nowMs = 0, hasEstablishedSession = false))
        // The skipped check does not consume the link's attempt.
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 1))
    }

    @Test
    fun `another current authenticated link to the peer suppresses revalidation`() {
        state.markAuthenticated(OLD_LINK, OLD_ADDRESS, PEER)
        currentLinks += OLD_LINK

        assertFalse(shouldRevalidate(NEW_LINK, nowMs = 0))

        // Once that link is gone the fresh link no longer has a covering proof.
        currentLinks -= OLD_LINK
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 1))
    }

    @Test
    fun `proof for a different peer does not cover the link`() {
        state.markAuthenticated(NEW_LINK, NEW_ADDRESS, OTHER_PEER)
        currentLinks += NEW_LINK

        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 0))
    }

    @Test
    fun `revalidation completed on the fresh link stops further attempts`() {
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 0))
        state.markAuthenticated(NEW_LINK, NEW_ADDRESS, PEER)
        currentLinks += NEW_LINK

        assertFalse(shouldRevalidate(NEW_LINK, nowMs = RETRY_INTERVAL_MS * 2))
    }

    @Test
    fun `unanswered revalidation may retry after the interval`() {
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 0))
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = RETRY_INTERVAL_MS))
        assertFalse(shouldRevalidate(NEW_LINK, nowMs = RETRY_INTERVAL_MS + 1))
    }

    @Test
    fun `each new link gets its own attempt and retiring a link resets it`() {
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 0))
        assertTrue(shouldRevalidate(OTHER_LINK, nowMs = 1))

        state.markAuthenticated(NEW_LINK, NEW_ADDRESS, PEER)
        state.retireLink(NEW_LINK)
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 2))
    }

    @Test
    fun `departed peer loses its link proofs and unauthenticated revalidation attempts`() {
        state.markAuthenticated(OLD_LINK, OLD_ADDRESS, PEER)
        currentLinks += OLD_LINK
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 0).not())

        state.retireLinks(PEER)

        assertTrue(shouldRevalidate(OLD_LINK, nowMs = 0))
        // Departing again clears the unauthenticated attempt timestamp on OLD_LINK too.
        state.retireLinks(PEER)
        assertTrue(shouldRevalidate(OLD_LINK, nowMs = 1))
    }

    @Test
    fun `releasing an unused reservation does not burn the link cooldown`() {
        val reservation = reserveRevalidation(NEW_LINK, nowMs = 100)
        assertTrue(reservation != null)
        assertFalse(shouldRevalidate(NEW_LINK, nowMs = 101))

        state.releaseRevalidation(reservation!!)

        // After releasing, the link is immediately eligible again.
        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 102))
        assertFalse(shouldRevalidate(NEW_LINK, nowMs = 103))
    }

    @Test
    fun `retiring peer proofs invalidates old session proofs while preserving cooldowns`() {
        state.markAuthenticated(OLD_LINK, OLD_ADDRESS, PEER)
        currentLinks += OLD_LINK
        assertFalse(shouldRevalidate(NEW_LINK, nowMs = 0))

        state.retirePeerProofs(PEER)

        assertTrue(shouldRevalidate(NEW_LINK, nowMs = 1))
        // Retiring proofs again does not clear the active cooldown on NEW_LINK.
        state.retirePeerProofs(PEER)
        assertFalse(shouldRevalidate(NEW_LINK, nowMs = 2))
    }

    @Test
    fun `isCurrentPeerLink callback is invoked without holding the NoiseLinkAuthState monitor`() {
        state.markAuthenticated(OLD_LINK, OLD_ADDRESS, PEER)
        var heldLockInCallback: Boolean? = null

        val reserved = state.reserveRevalidation(
            linkID = NEW_LINK,
            peerID = PEER,
            hasEstablishedSession = true,
            nowMs = 0,
            isCurrentPeerLink = { _, _, _ ->
                heldLockInCallback = Thread.holdsLock(state)
                false
            }
        )

        assertTrue(reserved != null)
        assertFalse(
            "isCurrentPeerLink must not execute while holding NoiseLinkAuthState's monitor",
            heldLockInCallback == true
        )
    }

    private fun reserveRevalidation(
        linkID: String,
        nowMs: Long,
        hasEstablishedSession: Boolean = true
    ): NoiseLinkAuthState.RevalidationReservation? = state.reserveRevalidation(
        linkID = linkID,
        peerID = PEER,
        hasEstablishedSession = hasEstablishedSession,
        nowMs = nowMs,
        isCurrentPeerLink = { link, _, _ -> link in currentLinks }
    )

    private fun shouldRevalidate(
        linkID: String,
        nowMs: Long,
        hasEstablishedSession: Boolean = true
    ): Boolean = state.shouldRevalidate(
        linkID = linkID,
        peerID = PEER,
        hasEstablishedSession = hasEstablishedSession,
        nowMs = nowMs,
        isCurrentPeerLink = { link, _, _ -> link in currentLinks }
    )

    private companion object {
        const val RETRY_INTERVAL_MS = 60_000L
        const val PEER = "0011223344556677"
        const val OTHER_PEER = "8899aabbccddeeff"
        const val OLD_LINK = "link-old"
        const val NEW_LINK = "link-new"
        const val OTHER_LINK = "link-other"
        const val OLD_ADDRESS = "transport-neighbor-old"
        const val NEW_ADDRESS = "transport-neighbor-new"
    }
}
