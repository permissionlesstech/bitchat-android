package com.bitchat.android.groups

import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val reportSearch = CrewReportSearch(relays)
        val search = launch { reportSearch.follow(listOf("key")) { if (reportSearch.markSeen(it.id)) found += it.id } }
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
        val reportSearch = CrewReportSearch(relays)
        val search = launch { reportSearch.follow(listOf("key")) { if (reportSearch.markSeen(it.id)) found += it.id } }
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
            val reportSearch = CrewReportSearch(relays)
            val search = launch { reportSearch.follow(listOf("key")) { reportSearch.markSeen(it.id) } }
            runCurrent()
            assertTrue(relays.asked <= CrewReportSearch.MAX_PAGES + 1)
            assertEquals(1, relays.open.size)
            search.cancel()
        }
    }

    @Test
    fun `rejected forged crew report does not poison seen for genuine copy from honest relay`() = runTest {
        val nowMs = 1_700_000_000_000L
        val groupID = ByteArray(16) { 1 }
        val slot = CrewFindSlot(
            "group",
            groupID,
            1,
            CrewFindKeys(ByteArray(32) { 1 }, groupID, 1, CrewFindKeys.hourOf(nowMs))
        )
        val genuine = requireNotNull(
            CrewFindEvents.seal(
                CrewFindReport(nowMs, position = null, hops = 0, beacon = ByteArray(16) { 7 }),
                slot.keys.publicKeyHex,
                nowMs
            )
        )
        val forged = genuine.copy(sig = "00".repeat(64))

        val relays = FakeRelays(
            mapOf("malicious" to listOf(forged), "honest" to listOf(genuine), "mirror" to listOf(genuine)),
            atOnce = 10
        )
        val reportSearch = CrewReportSearch(relays)
        var callbackCount = 0
        val accepted = mutableListOf<NostrEvent>()
        val search = launch {
            reportSearch.follow(listOf(slot.keys.publicKeyHex)) { candidate ->
                callbackCount += 1
                if (candidate.isValidSignature() && CrewFindEvents.open(candidate, slot) != null) {
                    if (reportSearch.markSeen(candidate.id)) accepted += candidate
                }
            }
        }
        runCurrent()

        assertEquals(listOf(genuine), accepted)
        assertTrue(reportSearch.isSeen(genuine.id))
        assertFalse(reportSearch.isSeen("unseen"))
        val callbacksAfterGenuine = callbackCount
        relays.open.first { it.url == "mirror" }.onEvent(genuine)
        assertEquals("repeat of seen id drops before invoking callback", callbacksAfterGenuine, callbackCount)
        search.cancel()
        runCurrent()
    }
}
