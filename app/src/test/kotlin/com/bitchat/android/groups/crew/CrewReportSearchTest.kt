package com.bitchat.android.groups.crew

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrewReportSearchTest {
    private class Subscription(val url: String, val until: Int?, val onEvent: (NostrEvent) -> Unit)

    /** Relays that send at most [atOnce] events, the newest first, as real ones do. */
    private class FakeRelays(private val stored: Map<String, List<NostrEvent>>, private val atOnce: Int) :
        CrewReportSearch.Relays {
        override val urls = stored.keys.toList()
        val open = mutableListOf<Subscription>()
        var asked = 0

        override fun subscribe(
            url: String,
            keys: Collection<String>,
            untilSeconds: Int?,
            onEvent: (NostrEvent) -> Unit,
            onStored: () -> Unit
        ): () -> Unit {
            asked += 1
            val subscription = Subscription(url, untilSeconds, onEvent).also(open::add)
            stored.getValue(url)
                .filter { untilSeconds == null || it.createdAt <= untilSeconds }
                .sortedByDescending { it.createdAt }
                .take(atOnce)
                .forEach(onEvent)
            onStored()
            return { open -= subscription }
        }
    }

    private fun event(id: Int, atSeconds: Int = id) = NostrEvent(
        id = "event-$id",
        pubkey = "",
        createdAt = atSeconds,
        kind = NostrKind.GIFT_WRAP,
        tags = emptyList(),
        content = ""
    )

    @Test
    fun `the oldest report is found behind many newer ones`() = runTest {
        val relays = FakeRelays(mapOf("a" to (1..95).map { event(it) }), atOnce = 10)
        val found = mutableListOf<String>()
        val search = launch { CrewReportSearch(relays).follow(listOf("key")) { found += it.id } }
        runCurrent()
        assertEquals((1..95).map { "event-$it" }.toSet(), found.toSet())
        assertEquals("each once", 95, found.size)

        // Only the question for new reports stays open.
        assertEquals(listOf(null), relays.open.map { it.until })
        relays.open.single().onEvent(event(96))
        assertEquals("event-96", found.last())

        search.cancel()
        runCurrent()
        assertTrue(relays.open.isEmpty())
    }

    @Test
    fun `each relay is read to its own end`() = runTest {
        val both = (50..80).map { event(it) }
        val relays = FakeRelays(mapOf("a" to both, "b" to both + event(1), "empty" to emptyList()), atOnce = 10)
        val found = mutableListOf<String>()
        val search = launch { CrewReportSearch(relays).follow(listOf("key")) { found += it.id } }
        runCurrent()
        assertEquals(32, found.size)
        assertTrue("event-1" in found)
        search.cancel()
    }

    @Test
    fun `reports of the same second and endless ones do not keep it asking`() = runTest {
        val sameSecond = FakeRelays(mapOf("a" to (1..30).map { event(it, atSeconds = 7) }), atOnce = 10)
        val endless = FakeRelays(mapOf("a" to (1..1_000).map { event(it) }), atOnce = 2)
        listOf(sameSecond, endless).forEach { relays ->
            val search = launch { CrewReportSearch(relays).follow(listOf("key")) { } }
            runCurrent()
            assertTrue(relays.asked <= CrewReportSearch.MAX_PAGES + 1)
            assertEquals(1, relays.open.size)
            search.cancel()
        }
    }
}
