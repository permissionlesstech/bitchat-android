package com.bitchat.android.miniapps

import com.bitchat.android.groups.GroupEnvironment
import com.bitchat.android.miniapps.MiniAppFrame.Body
import com.bitchat.android.miniapps.MiniAppRelayOutbox.Recipient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniAppRelayOutboxTest {
    private val bob = Recipient("contact_bob", "bob")
    private val carol = Recipient("group", "carol")
    private val dave = Recipient("group", "dave")
    private val session = ByteArray(16) { 7 }

    /** Takes [burst] events at once and then one every three seconds. */
    private inner class FakeRelays(private val burst: Int = 10) : MiniAppRelayOutbox.Relays {
        override var nowMs = 1_000_000L
        val published = mutableListOf<Pair<Recipient, Body>>()
        val wanted = mutableListOf<() -> Boolean>()
        var isConnected = true
        var isTaken = true
        var isReachable = true
        private var left = burst.toDouble()
        private var atMs = nowMs
        private val tasks = mutableListOf<Pair<Long, () -> Unit>>()

        override fun waitMs(events: Int): Long? {
            if (!isConnected) return null
            left = minOf(burst.toDouble(), left + (nowMs - atMs) / 3_000.0)
            atMs = nowMs
            return ((minOf(events, burst) - left).coerceAtLeast(0.0) * 3_000).toLong()
        }

        override fun publish(
            to: Recipient,
            frame: ByteArray,
            isAnswer: Boolean,
            isWanted: () -> Boolean,
            onResult: (Boolean) -> Unit
        ): Boolean {
            if (!isReachable) return false
            wanted += isWanted
            published += to to requireNotNull(MiniAppFrame.decode(frame)).body
            val answer = isTaken
            schedule(200) {
                left -= 1
                onResult(answer)
            }
            return true
        }

        override fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable {
            val task = nowMs + delayMs to action
            tasks += task
            return GroupEnvironment.Cancellable { tasks.removeAll { it === task } }
        }

        fun pass(ms: Long) {
            val end = nowMs + ms
            while (true) {
                val next = tasks.minByOrNull { it.first }?.takeIf { it.first <= end } ?: break
                tasks.removeAll { it === next }
                nowMs = maxOf(nowMs, next.first)
                next.second()
            }
            nowMs = end
        }

        fun entries(to: Recipient) =
            published.filter { it.first == to }.flatMap { (it.second as? Body.Data)?.entries.orEmpty() }.map { it.sequence }
    }

    private fun data(vararg sequences: Int, bytes: Int = 20) =
        MiniAppFrame(session, Body.Data(sequences.map { MiniAppEntry(it, it, ByteArray(bytes) { 'x'.code.toByte() }) }))

    private fun sync(next: Int) = MiniAppFrame(session, Body.Sync(mapOf("0011223344556677" to next)))

    @Test
    fun `what is on its way ends with its chat and does not come back`() {
        val relays = FakeRelays().apply { isTaken = false }
        val outbox = MiniAppRelayOutbox(relays)
        outbox.add(bob, data(1))
        outbox.add(carol, data(1))
        outbox.forget(bob.conversationID)
        assertEquals(listOf(false, true), relays.wanted.map { it() })
        relays.isTaken = true
        relays.pass(60_000)
        assertEquals(listOf(1), relays.entries(bob))
        assertEquals(listOf(1, 1), relays.entries(carol))
        outbox.add(bob, data(2))
        assertTrue(relays.wanted.last()())
    }

    @Test
    fun `many tiny messages still make frames that can be read`() {
        val relays = FakeRelays().apply { isConnected = false }
        val outbox = MiniAppRelayOutbox(relays)
        outbox.add(bob, data(*IntArray(2_000) { it + 1 }, bytes = 1))
        relays.isConnected = true
        relays.pass(120_000)
        assertEquals(List(2_000) { it + 1 }, relays.entries(bob))
    }

    @Test
    fun `a move goes out at once`() {
        val relays = FakeRelays()
        MiniAppRelayOutbox(relays).add(bob, data(1))
        assertEquals(listOf(1), relays.entries(bob))
    }

    @Test
    fun `a minute of quick drawing takes few events and loses no stroke`() {
        val relays = FakeRelays()
        val outbox = MiniAppRelayOutbox(relays)
        (1..60).forEach {
            outbox.add(bob, data(it))
            // The other one draws just as fast.
            outbox.add(bob, sync(it + 1))
            relays.pass(1_000)
        }
        relays.pass(10_000)
        assertEquals((1..60).toList(), relays.entries(bob))
        assertEquals(61, (relays.published.last { it.second is Body.Sync }.second as Body.Sync).next.values.single())
        assertTrue("${relays.published.size} events", relays.published.size <= 35)
    }

    @Test
    fun `everyone in a group gets everything within the same limit`() {
        val relays = FakeRelays()
        val outbox = MiniAppRelayOutbox(relays)
        (1..60).forEach { stroke ->
            listOf(carol, dave).forEach { outbox.add(it, data(stroke)) }
            relays.pass(1_000)
        }
        relays.pass(10_000)
        assertEquals((1..60).toList(), relays.entries(carol))
        assertEquals((1..60).toList(), relays.entries(dave))
        assertTrue("${relays.published.size} events", relays.published.size <= 35)
    }

    @Test
    fun `quick confirmations become one`() {
        val relays = FakeRelays()
        val outbox = MiniAppRelayOutbox(relays)
        (2..6).forEach {
            outbox.add(bob, sync(it))
            relays.pass(300)
        }
        relays.pass(5_000)
        val confirmed = relays.published.map { (it.second as Body.Sync).next.values.single() }
        assertEquals(listOf(2, 6), confirmed)
    }

    @Test
    fun `a long history goes out in frames that are small enough`() {
        val relays = FakeRelays()
        MiniAppRelayOutbox(relays).add(bob, data(1, 2, 3, bytes = 3_000))
        relays.pass(1_000)
        assertEquals(2, relays.published.size)
        assertEquals(listOf(1, 2, 3), relays.entries(bob))
    }

    @Test
    fun `whoever comes back has not left`() {
        val relays = FakeRelays().apply { isConnected = false }
        val outbox = MiniAppRelayOutbox(relays)
        outbox.add(bob, MiniAppFrame(session, Body.Gone))
        outbox.add(bob, MiniAppFrame(session, Body.Here(wantsAnswer = true)))
        relays.isConnected = true
        outbox.onRelaysConnected()
        relays.pass(1_000)
        assertTrue(relays.published.single().second is Body.Here)
    }

    @Test
    fun `what no relay took is sent again, but not forever`() {
        val relays = FakeRelays().apply { isTaken = false }
        MiniAppRelayOutbox(relays).add(bob, data(1))
        relays.pass(10 * 60_000)
        assertEquals(1 + MiniAppRelayOutbox.MAX_FAILURES, relays.published.size)
    }

    @Test
    fun `nothing goes to someone who is gone for good or after a wipe`() {
        val relays = FakeRelays().apply { isConnected = false }
        val outbox = MiniAppRelayOutbox(relays)
        outbox.add(bob, data(1))
        outbox.add(carol, data(1))
        outbox.forget("group")
        relays.isConnected = true
        relays.isReachable = false
        relays.pass(60_000)
        relays.isReachable = true
        relays.pass(60_000)
        assertEquals(0, relays.published.size)
        relays.isConnected = false
        outbox.add(bob, data(2))
        outbox.clear()
        relays.isConnected = true
        relays.pass(60_000)
        assertEquals(0, relays.published.size)
    }
}
