package com.bitchat.android.nostr.relay

import org.junit.Assert.assertEquals
import org.junit.Test

class NostrPublishConfirmationsTest {
    private val confirmations = NostrPublishConfirmations()
    private val results = mutableListOf<Boolean>()

    private fun expect() = confirmations.expect("event", setOf("a", "b")) { results += it }

    @Test
    fun `one acceptance is enough and is reported once`() {
        expect()
        confirmations.onAnswer("event", "a", accepted = false)
        assertEquals(emptyList<Boolean>(), results)
        confirmations.onAnswer("event", "b", accepted = true)
        confirmations.onAnswer("event", "a", accepted = true)
        confirmations.onTimeout("event")
        assertEquals(listOf(true), results)
    }

    @Test
    fun `fails once every relay has refused or gone away`() {
        expect()
        confirmations.onAnswer("event", "a", accepted = false)
        confirmations.onAnswer("event", "a", accepted = false)
        confirmations.onRelayGone("b")
        assertEquals(listOf(false), results)
    }

    @Test
    fun `answers from other relays and about other events do not count`() {
        expect()
        confirmations.onAnswer("event", "c", accepted = true)
        confirmations.onAnswer("other", "a", accepted = true)
        assertEquals(emptyList<Boolean>(), results)
        confirmations.onTimeout("event")
        assertEquals(listOf(false), results)
    }

    @Test
    fun `disconnecting fails everything that is open`() {
        expect()
        confirmations.failAll()
        confirmations.failAll()
        assertEquals(listOf(false), results)
    }
}
