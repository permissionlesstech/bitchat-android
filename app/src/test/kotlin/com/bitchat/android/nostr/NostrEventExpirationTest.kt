package com.bitchat.android.nostr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NostrEventExpirationTest {

    @Test
    fun `event without an expiration tag has no expiration`() {
        assertNull(event(listOf(listOf("g", "u4pruydq"))).expirationSeconds())
    }

    @Test
    fun `expiration tag gives its Unix seconds`() {
        assertEquals(
            1_700_000_000L,
            event(listOf(listOf("expiration", "1700000000"))).expirationSeconds()
        )
    }

    @Test
    fun `unreadable expiration values are skipped`() {
        assertNull(event(listOf(listOf("expiration", "soon"))).expirationSeconds())
        assertNull(event(listOf(listOf("expiration"))).expirationSeconds())
        assertEquals(
            42L,
            event(listOf(listOf("expiration", "soon"), listOf("expiration", "42"))).expirationSeconds()
        )
    }

    @Test
    fun `first readable expiration tag wins`() {
        assertEquals(
            10L,
            event(listOf(listOf("expiration", "10"), listOf("expiration", "20"))).expirationSeconds()
        )
    }

    private fun event(tags: List<List<String>>) = NostrEvent(
        pubkey = "00".repeat(32),
        createdAt = 1,
        kind = NostrKind.TEXT_NOTE,
        tags = tags,
        content = "note"
    )
}
