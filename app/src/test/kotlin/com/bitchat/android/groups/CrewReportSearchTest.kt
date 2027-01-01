package com.bitchat.android.groups

import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrKind
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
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
    fun `repeated invalid crew report replays coalesce in GroupRuntime while genuine same-id copy delivers`() = runTest {
        val nowMs = 1_700_000_000_000L
        val groupID = ByteArray(16) { 1 }
        val activeSlot = CrewFindSlot(
            "group",
            groupID,
            1,
            CrewFindKeys(ByteArray(32) { 1 }, groupID, 1, CrewFindKeys.hourOf(nowMs))
        )
        val futureSlot = CrewFindSlot(
            "group",
            groupID,
            1,
            CrewFindKeys(ByteArray(32) { 1 }, groupID, 1, CrewFindKeys.hourOf(nowMs) + 1)
        )
        val expectedReport = CrewFindReport(nowMs, position = null, hops = 0, beacon = ByteArray(16) { 7 })
        val genuine = requireNotNull(CrewFindEvents.seal(expectedReport, activeSlot.keys.publicKeyHex, nowMs))
        val forged = genuine.copy(sig = "00".repeat(64))
        val futureReport = requireNotNull(
            CrewFindEvents.seal(
                CrewFindReport(nowMs, position = null, hops = 0, beacon = ByteArray(16) { 9 }),
                futureSlot.keys.publicKeyHex,
                nowMs
            )
        )
        val slotsByKey = mapOf(activeSlot.keys.publicKeyHex to activeSlot)

        val relays = FakeRelays(
            mapOf(
                "malicious-a" to listOf(forged),
                "malicious-b" to listOf(forged),
                "honest" to emptyList(),
                "mirror" to emptyList()
            ),
            atOnce = 1
        )
        val reportSearch = CrewReportSearch(relays)
        val testReader = StandardTestDispatcher(testScheduler)
        var scheduledVerifications = 0
        val countingReader = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                scheduledVerifications += 1
                testReader.dispatch(context, block)
            }
        }
        var callbackCount = 0
        val accepted = mutableListOf<Pair<CrewFindSlot, ByteArray>>()
        val search = launch {
            reportSearch.follow(slotsByKey.keys) { candidate ->
                callbackCount += 1
                GroupRuntime.readReport(
                    reportSearch,
                    candidate,
                    slotsByKey,
                    this,
                    countingReader
                ) { slot, bytes -> accepted += slot to bytes }
            }
        }
        runCurrent()

        val maliciousLive = relays.open.first { it.url == "malicious-a" }
        repeat(20) { maliciousLive.onEvent(forged) }
        maliciousLive.onEvent(futureReport)
        runCurrent()

        assertEquals(
            "repeated invalid replays across pages, relays, and live pushes schedule one verification",
            1,
            scheduledVerifications
        )
        assertTrue(accepted.isEmpty())
        assertFalse(reportSearch.isSeen(forged.id))
        assertTrue(
            "unrelated slot frame dropped before claimAttempt must remain unclaimed",
            reportSearch.claimAttempt(futureReport)
        )

        relays.open.first { it.url == "honest" }.onEvent(genuine)
        runCurrent()
        assertEquals(1, accepted.size)
        assertEquals(activeSlot, accepted.single().first)
        assertArrayEquals(expectedReport.encode(), accepted.single().second)
        assertEquals("genuine same-id copy still verifies once", 2, scheduledVerifications)
        assertTrue(reportSearch.isSeen(genuine.id))
        assertFalse(reportSearch.isSeen("unseen"))

        val callbacksAfterGenuine = callbackCount
        relays.open.first { it.url == "mirror" }.onEvent(genuine)
        maliciousLive.onEvent(forged)
        maliciousLive.onEvent(genuine.copy(sig = "11".repeat(64)))
        runCurrent()
        assertEquals("repeat of seen id drops before invoking callback", callbacksAfterGenuine, callbackCount)
        assertEquals("seen id schedules no further verification", 2, scheduledVerifications)
        search.cancel()
        runCurrent()
    }

    @Test
    fun `claimAttempt distinguishes null vs empty sig, tag boundaries, and single-field changes`() {
        val search = CrewReportSearch(FakeRelays(emptyMap(), atOnce = 1))
        val base = NostrEvent(
            id = "id-1",
            pubkey = "pk-1",
            createdAt = 100,
            kind = NostrKind.GIFT_WRAP,
            tags = listOf(listOf("a", "b")),
            content = "payload",
            sig = null
        )
        assertTrue(search.claimAttempt(base))
        assertFalse(search.claimAttempt(base.copy()))

        val distinctVariants = listOf(
            base.copy(sig = ""),
            base.copy(sig = "aa"),
            base.copy(tags = listOf(listOf("a"), listOf("b"))),
            base.copy(tags = listOf(listOf("🚀", "b"))),
            base.copy(tags = listOf(listOf("🚀b"))),
            base.copy(id = "id-2"),
            base.copy(pubkey = "pk-2"),
            base.copy(createdAt = 101),
            base.copy(kind = NostrKind.GIFT_WRAP + 1),
            base.copy(content = "payload-2")
        )
        distinctVariants.forEach { variant ->
            assertTrue("distinct variant should claim once: $variant", search.claimAttempt(variant))
            assertFalse("repeat of variant should coalesce: $variant", search.claimAttempt(variant.copy()))
        }

        assertTrue(search.markSeen(base.id))
        assertFalse(
            "accepted event id rejects new unattempted variants before hashing",
            search.claimAttempt(base.copy(sig = "ff"))
        )
    }

    @Test
    fun `claimAttempt bounds cache size with access-order LRU eviction`() {
        assertTrue(
            runCatching {
                CrewReportSearch(FakeRelays(emptyMap(), atOnce = 1), maxAttemptedFingerprints = 0)
            }.exceptionOrNull() is IllegalArgumentException
        )

        val search = CrewReportSearch(FakeRelays(emptyMap(), atOnce = 1), maxAttemptedFingerprints = 2)
        val e1 = event(1)
        val e2 = event(2)
        val e3 = event(3)

        assertTrue(search.claimAttempt(e1))
        assertTrue(search.claimAttempt(e2))
        // Refresh e1 so e2 becomes the least-recently-used entry.
        assertFalse(search.claimAttempt(e1))
        assertTrue(search.claimAttempt(e3))

        assertFalse("refreshed entry e1 stays cached", search.claimAttempt(e1))
        assertFalse("newest entry e3 stays cached", search.claimAttempt(e3))
        assertTrue("least-recently-used entry e2 was evicted", search.claimAttempt(e2))
        assertTrue("inserting e2 evicted the oldest remaining entry e1", search.claimAttempt(e1))
    }
}
