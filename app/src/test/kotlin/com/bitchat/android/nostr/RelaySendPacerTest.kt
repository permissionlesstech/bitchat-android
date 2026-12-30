package com.bitchat.android.nostr

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelaySendPacerTest {
    private val relay = "wss://a.example"
    private val sent = mutableListOf<Pair<String, Long>>()

    private fun TestScope.pacer() = RelaySendPacer(backgroundScope) { currentTime }

    private fun TestScope.send(
        pacer: RelaySendPacer,
        name: String,
        priority: RelayPriority = RelayPriority.MESSAGE,
        to: String = relay
    ) = backgroundScope.launch { if (pacer.awaitTurn(to, priority)) sent += name to currentTime }

    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `a few events go out at once and the rest one by one`() = runTest {
        val pacer = pacer()
        repeat(RelaySendPacer.BURST + 5) { send(pacer, "$it") }
        runCurrent()
        assertEquals(RelaySendPacer.BURST, sent.size)
        wait(3 * RelaySendPacer.INTERVAL_MS)
        assertEquals(RelaySendPacer.BURST + 3, sent.size)
        assertEquals(sent.map { it.first }, sent.indices.map { "$it" })
    }

    @Test
    fun `a busy relay does not hold up another`() = runTest {
        val pacer = pacer()
        repeat(RelaySendPacer.BURST + 1) { send(pacer, "$it") }
        send(pacer, "elsewhere", to = "wss://b.example")
        runCurrent()
        assertTrue("elsewhere" in sent.map { it.first })
    }

    @Test
    fun `messages go before receipts and those before what nobody waits for`() = runTest {
        val pacer = pacer()
        repeat(RelaySendPacer.BURST) { send(pacer, "first") }
        runCurrent()
        sent.clear()
        send(pacer, "background", RelayPriority.BACKGROUND)
        send(pacer, "receipt", RelayPriority.RECEIPT)
        send(pacer, "message")
        wait(60_000)
        assertEquals(listOf("message", "receipt", "background"), sent.map { it.first })
    }

    @Test
    fun `background traffic always leaves room for messages`() = runTest {
        val pacer = pacer()
        repeat(200) { send(pacer, "background", RelayPriority.BACKGROUND) }
        wait(120_000)
        val expected = RelaySendPacer.BACKGROUND_BURST + 120_000 / RelaySendPacer.BACKGROUND_INTERVAL_MS
        assertEquals(expected.toInt(), sent.size)
        sent.clear()
        repeat(RelaySendPacer.BURST / 2) { send(pacer, "message") }
        runCurrent()
        assertEquals(RelaySendPacer.BURST / 2, sent.count { it.first == "message" })
    }

    @Test
    fun `a refusal pauses the relay and slows it down, once for everything on its way`() = runTest {
        val pacer = pacer()
        repeat(5) { pacer.onRateLimited(relay) }
        repeat(4) { send(pacer, "$it") }
        wait(RelaySendPacer.FIRST_PAUSE_MS)
        assertTrue(sent.isEmpty())
        wait(60_000)
        assertEquals(4, sent.size)
        assertEquals(listOf(2_000L, 2_000L, 2_000L), sent.map { it.second }.zipWithNext { a, b -> b - a })
    }

    @Test
    fun `everyone still gets a turn at the slowest pace`() = runTest {
        val pacer = pacer()
        repeat(10) {
            pacer.onRateLimited(relay)
            wait(RelaySendPacer.FIRST_PAUSE_MS shl RelaySendPacer.MAX_SLOWDOWN)
        }
        RelayPriority.entries.forEach { send(pacer, it.name, it) }
        wait(10 * 60_000)
        assertEquals(RelayPriority.entries.map { it.name }, sent.map { it.first })
    }

    @Test
    fun `the pace recovers when the relay no longer objects`() = runTest {
        val pacer = pacer()
        pacer.onRateLimited(relay)
        wait(RelaySendPacer.RECOVERY_MS + RelaySendPacer.FIRST_PAUSE_MS)
        repeat(RelaySendPacer.BURST) { send(pacer, "$it") }
        runCurrent()
        assertEquals(RelaySendPacer.BURST, sent.size)
    }

    @Test
    fun `whoever waits too long or for a relay that is gone gives up`() = runTest {
        val pacer = pacer()
        pacer.onRateLimited(relay)
        val results = mutableListOf<Boolean>()
        backgroundScope.launch { results += pacer.awaitTurn(relay, RelayPriority.MESSAGE, maxWaitMs = 1_000) }
        backgroundScope.launch { results += pacer.awaitTurn(relay, RelayPriority.MESSAGE) }
        wait(1_000)
        assertEquals(listOf(false), results)
        pacer.onDisconnected(relay)
        runCurrent()
        assertEquals(listOf(false, false), results)
    }

    @Test
    fun `whoever can put more into one event learns when there is room`() = runTest {
        val pacer = pacer()
        fun waitMs(count: Int = 1) = pacer.waitMs(relay, RelayPriority.BACKGROUND, count)
        assertEquals(0L, waitMs())
        repeat(RelaySendPacer.BACKGROUND_BURST - 1) { send(pacer, "$it", RelayPriority.BACKGROUND) }
        runCurrent()
        assertEquals(0L, waitMs())
        assertEquals(RelaySendPacer.BACKGROUND_INTERVAL_MS, waitMs(count = 2))
        assertEquals("others do not wait for it", 0L, pacer.waitMs(relay, RelayPriority.MESSAGE))
        pacer.onRateLimited(relay)
        assertEquals(RelaySendPacer.FIRST_PAUSE_MS, waitMs())
    }

    @Test
    fun `the first message after a pause that is long over goes out at once`() = runTest {
        val pacer = pacer()
        pacer.onRateLimited(relay)
        wait(RelaySendPacer.FIRST_PAUSE_MS + 60_000)
        val startMs = currentTime
        send(pacer, "first")
        runCurrent()
        assertEquals(listOf("first" to startMs), sent)
    }

    @Test
    fun `a turn that is given back goes to the next one`() = runTest {
        val pacer = pacer()
        repeat(RelaySendPacer.BURST) { send(pacer, "$it") }
        send(pacer, "next")
        runCurrent()
        assertEquals(RelaySendPacer.BURST, sent.size)
        pacer.giveBack(relay, RelayPriority.MESSAGE)
        runCurrent()
        assertEquals("next" to 0L, sent.last())
    }

    @Test
    fun `relays that are back at full pace are not remembered`() = runTest {
        val pacer = pacer()
        repeat(100) {
            send(pacer, "$it", to = "wss://$it.example")
            wait(RelaySendPacer.INTERVAL_MS)
        }
        assertTrue("${pacer.rememberedRelays}", pacer.rememberedRelays <= 2)
    }

    @Test
    fun `a relay that objected is remembered until it is forgotten`() = runTest {
        val pacer = pacer()
        pacer.onRateLimited(relay)
        wait(60_000)
        send(pacer, "elsewhere", to = "wss://b.example")
        runCurrent()
        assertEquals(2, pacer.rememberedRelays)
        pacer.forgetAllBut(listOf("wss://b.example"))
        assertEquals(1, pacer.rememberedRelays)
    }

    @Test
    fun `only a rate limit counts as one`() {
        assertTrue(RelaySendPacer.isRateLimit("rate-limited: you are noting too much"))
        assertTrue(RelaySendPacer.isRateLimit("rate limit exceeded"))
        assertFalse(RelaySendPacer.isRateLimit("blocked: not on the list"))
        assertFalse(RelaySendPacer.isRateLimit("invalid: separate limits"))
        assertFalse(RelaySendPacer.isRateLimit(null))
    }
}
