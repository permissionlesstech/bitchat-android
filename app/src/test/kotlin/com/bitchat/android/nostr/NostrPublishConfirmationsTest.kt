package com.bitchat.android.nostr

import org.junit.Assert.assertEquals
import org.junit.Test

class NostrPublishConfirmationsTest {
    private val confirmations = NostrPublishConfirmations()
    private val results = mutableListOf<Boolean>()

    private lateinit var attempt: NostrPublishConfirmations.Pending

    private fun expect() {
        attempt = confirmations.expect("event", setOf("a", "b")) { results += it }
    }

    @Test
    fun `one acceptance is enough and is reported once`() {
        expect()
        confirmations.onAnswer("event", "a", accepted = false)
        assertEquals(emptyList<Boolean>(), results)
        confirmations.onAnswer("event", "b", accepted = true)
        confirmations.onAnswer("event", "a", accepted = true)
        confirmations.onTimeout("event", attempt)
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
        confirmations.onTimeout("event", attempt)
        assertEquals(listOf(false), results)
    }

    @Test
    fun `a refused event is sent again only once another relay has accepted it`() {
        val again = mutableListOf<String>()
        expect()
        confirmations.onRefusedForNow("event", "a") { again += "a" }
        assertEquals(emptyList<String>(), again)
        confirmations.onAnswer("event", "b", accepted = true)
        assertEquals(listOf("a"), again)
        confirmations.onRefusedForNow("event", "c") { again += "c" }
        assertEquals(listOf("a", "c"), again)
        assertEquals(listOf(true), results)
    }

    @Test
    fun `a refused event is left to the caller when every relay fails`() {
        val again = mutableListOf<String>()
        expect()
        confirmations.onRefusedForNow("event", "a") { again += "a" }
        confirmations.onRefusedForNow("event", "b") { again += "b" }
        expect()
        confirmations.onRefusedForNow("event", "a") { again += "a" }
        confirmations.onTimeout("event", attempt)
        assertEquals(listOf(false, false), results)
        assertEquals(emptyList<String>(), again)
    }

    @Test
    fun `the timeout of an earlier attempt does not fail the next one`() {
        expect()
        val earlier = attempt
        confirmations.failAll()
        expect()
        confirmations.onTimeout("event", earlier)
        assertEquals(listOf(false), results)
        confirmations.onAnswer("event", "a", accepted = true)
        assertEquals(listOf(false, true), results)
    }

    @Test
    fun `disconnecting fails everything that is open`() {
        expect()
        confirmations.failAll()
        confirmations.failAll()
        assertEquals(listOf(false), results)
    }
}
