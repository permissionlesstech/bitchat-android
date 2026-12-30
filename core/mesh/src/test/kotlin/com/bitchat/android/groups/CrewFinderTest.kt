package com.bitchat.android.groups

import com.bitchat.android.mesh.HeardCrewBeacon
import com.bitchat.android.util.hexEncodedString
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two members of one crew and what their devices know. Coordinates are near 0°/0°. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrewFinderTest {
    private val ada = TestPerson(1)
    private val ben = TestPerson(2)
    private val groups = MemoryVault()
    private val crewID: String = GroupStore(groups) { START_MS }.run {
        load()
        val id = create("Trip", ada.member())!!.group.peerID
        rotate(id, listOf(ada.member(), ben.member()), listOf(ada.fingerprint), ada.fingerprint)
        id
    }

    private inner class Phone(private val test: TestScope, val person: TestPerson, val seenVault: MemoryVault = MemoryVault()) :
        CrewFinderDevice {
        val clock = { START_MS + clockSkewMs + test.testScheduler.currentTime }
        var clockSkewMs = 0L
        val groupVault = MemoryVault().also { it.bytes = groups.bytes }
        val store = GroupStore(groupVault, clock).also { it.load() }
        val radar = CrewRadarStore(test.backgroundScope, clock)
        val finder = CrewFinder(test.backgroundScope, store, radar, seenVault, this, clock)
        val sent = mutableListOf<Pair<ByteArray, String>>()
        val reported = mutableListOf<ByteArray>()
        val discarded = mutableListOf<String>()
        val blocked = mutableSetOf<String>()
        var known: KnownPosition? = null
        /** What the next reading of the location finds. */
        var next: KnownPosition? = null
        var readingTakesMs = 0L
        var refreshCount = 0

        override var isSuspended = false
        override fun myFingerprint() = person.fingerprint
        override fun sign(data: ByteArray) = person.sign(data)
        override fun isBlocked(fingerprint: String, nostrPubkeyHex: String?) = fingerprint in blocked
        override fun batteryPercent(): Int? = 55
        override fun broadcast(beacon: ByteArray, senderID: ByteArray) {
            sent += beacon to senderID.hexEncodedString()
        }
        override fun report(beacon: ByteArray, conversationID: String, epoch: Long) {
            reported += beacon
        }
        override fun discardReports(conversationID: String) {
            discarded += conversationID
        }
        override fun knownPosition() = known
        override suspend fun refreshPosition(maxAgeMs: Long): Boolean {
            refreshCount += 1
            if (known.let { it != null && it.ageMs <= maxAgeMs }) return false
            val found = next ?: return false
            delay(readingTakesMs)
            known = found
            next = null
            return true
        }

        fun hears(beacon: Pair<ByteArray, String>, hops: Int = 0) =
            finder.onBeacon(HeardCrewBeacon(beacon.first, beacon.second, hops, clock()))

        fun lastSeen(of: TestPerson): CrewLastSeen? = radar.pins.value[crewID]?.get(of.fingerprint)?.lastSeen

        /** What a stranger's phone at [position] would report about [beacon], if someone looked for it. */
        fun getsReport(beacon: ByteArray, position: CrewFindPosition?, heardAtMs: Long = clock(), hops: Int = 0): Boolean {
            val key = CrewFindBeacon.publicKey(beacon)!!.hexEncodedString()
            val slot = finder.lookupSlots(crewID).firstOrNull { it.keys.publicKeyHex == key } ?: return false
            finder.onReport(slot, CrewFindReport(heardAtMs, position, hops, beacon).encode())
            return true
        }
    }

    private fun Phone.beFound() = store.update(crewID) { it.copy(isFindable = true) }

    @Test
    fun `without a location, beacons still go out every minute`() = runTest {
        val phone = Phone(this, ada)
        phone.finder.start()
        advanceTimeBy(1_000)
        assertTrue(phone.sent.isEmpty())

        phone.beFound()
        advanceTimeBy(3 * CrewFinder.BEACON_INTERVAL_MS + 1)
        assertEquals(4, phone.sent.size)
    }

    @Test
    fun `whoever comes near gets a beacon at once, and a crowd not one each`() = runTest {
        val phone = Phone(this, ada).apply { known = KnownPosition(CrewFindPosition(1, 1, 9), 0) }
        phone.finder.start()
        phone.finder.onLinkReady()
        advanceTimeBy(1_000)
        assertTrue("nothing while nobody may find us", phone.sent.isEmpty())

        phone.beFound()
        advanceTimeBy(30_000)
        assertEquals("nor for a link from before", 1, phone.sent.size)
        phone.finder.onLinkReady()
        runCurrent()
        assertEquals(2, phone.sent.size)

        repeat(10) {
            advanceTimeBy(500)
            phone.finder.onLinkReady()
        }
        advanceTimeBy(CrewFinder.MIN_BEACON_GAP_MS)
        assertEquals("one for all of them", 3, phone.sent.size)

        // A minute after the first one, which went out in the first second.
        advanceTimeBy(1_000 + CrewFinder.BEACON_INTERVAL_MS - phone.clock() + START_MS + 1)
        assertEquals("the regular one is still on time", 4, phone.sent.size)
    }

    @Test
    fun `a regular beacon counts for the gap, and for whoever waits for one`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        // The regular ones go out at 0 and 60 seconds.
        advanceTimeBy(52_000)
        phone.finder.onLinkReady()
        advanceTimeBy(2_000)
        assertEquals(2, phone.sent.size)
        phone.finder.onLinkReady()
        advanceTimeBy(26_000)
        assertEquals("the regular one served them", 3, phone.sent.size)

        // As before, but someone else comes right after the regular one.
        advanceTimeBy(32_000)
        phone.finder.onLinkReady()
        advanceTimeBy(1_000)
        phone.finder.onLinkReady()
        advanceTimeBy(8_000)
        phone.finder.onLinkReady()
        advanceTimeBy(8_000)
        assertEquals("not within 10 seconds of the regular one", 5, phone.sent.size)
        advanceTimeBy(2_000)
        assertEquals(6, phone.sent.size)
    }

    @Test
    fun `someone who comes near does not wait for a location`() = runTest {
        val phone = Phone(this, ada).apply {
            next = KnownPosition(CrewFindPosition(1, 1, 9), 0)
            readingTakesMs = 8_000
            beFound()
            finder.start()
        }
        advanceTimeBy(1_000)
        assertTrue(phone.sent.isEmpty())
        phone.finder.onLinkReady()
        runCurrent()
        assertEquals(1, phone.sent.size)
        advanceTimeBy(8_000)
        assertNotEquals("its position is not taken for the same beacon", phone.sent[0].second, phone.sent[1].second)
    }

    @Test
    fun `a stranger's phone adds the place that a lost one does not know`() = runTest {
        val lost = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val home = Phone(this, ben)

        assertTrue(home.getsReport(lost.sent.single().first, CrewFindPosition(1_000, 2_000, 10), hops = 1))

        val seen = home.lastSeen(ada)!!
        assertEquals(55, seen.batteryPercent)
        assertEquals(START_MS, seen.heardAtMs)
        assertFalse(seen.sighting!!.isOwn)
        assertEquals(1_000, seen.sighting.location.latitudeMicrodegrees)
        // Two radio links away from that phone at most.
        assertEquals(210, seen.sighting.location.accuracyMeters)
        val pin = home.radar.pins.value.getValue(crewID).getValue(ada.fingerprint)
        assertEquals(ada.nickname, pin.nickname)
        assertTrue(pin.isPlaceLastSeen)
    }

    @Test
    fun `a member nearby adds where they are themselves`() = runTest {
        val lost = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val near = Phone(this, ben).apply { known = KnownPosition(CrewFindPosition(500, 500, 5), 10_000) }
        near.hears(lost.sent.single())
        assertEquals(105, near.lastSeen(ada)!!.sighting!!.location.accuracyMeters)

        // One that does not know either still tells that they are around.
        val blind = Phone(this, ben)
        blind.hears(lost.sent.single())
        assertNull(blind.lastSeen(ada)!!.sighting)
    }

    @Test
    fun `their own position is preferred, with its age`() = runTest {
        val found = Phone(this, ada).apply {
            known = KnownPosition(CrewFindPosition(700, 700, 9), 20_000)
            beFound()
            finder.start()
        }
        runCurrent()
        val home = Phone(this, ben)
        home.getsReport(found.sent.single().first, CrewFindPosition(1_000, 2_000, 10))
        val sighting = home.lastSeen(ada)!!.sighting!!
        assertTrue(sighting.isOwn)
        assertEquals(700, sighting.location.latitudeMicrodegrees)
        assertEquals(START_MS - 20_000, sighting.atMs)
    }

    @Test
    fun `a position found quickly goes out with the first beacon`() = runTest {
        val phone = Phone(this, ada).apply {
            next = KnownPosition(CrewFindPosition(700, 700, 9), 0)
            readingTakesMs = 3_000
            beFound()
            finder.start()
        }
        advanceTimeBy(20_000)
        val home = Phone(this, ben)
        home.hears(phone.sent.single())
        assertEquals(700, home.lastSeen(ada)!!.sighting!!.location.latitudeMicrodegrees)
    }

    @Test
    fun `a position that takes long follows as if from a new sender, so that nobody skips it`() = runTest {
        val phone = Phone(this, ada).apply {
            next = KnownPosition(CrewFindPosition(700, 700, 9), 0)
            readingTakesMs = 25_000
            beFound()
            finder.start()
        }
        advanceTimeBy(26_000)
        assertEquals(2, phone.sent.size)
        assertNotEquals(phone.sent[0].second, phone.sent[1].second)

        advanceTimeBy(CrewFinder.BEACON_INTERVAL_MS)
        assertEquals("then it stays the same", phone.sent[1].second, phone.sent[2].second)
    }

    @Test
    fun `the last place of a share that breaks off is found by members who were away`() = runTest {
        val phone = Phone(this, ada).apply { known = KnownPosition(CrewFindPosition(700, 700, 9), 0) }
        phone.finder.start()
        phone.radar.startSharing(crewID, CrewShareDuration.ONE_HOUR)
        advanceTimeBy(CrewFinder.REPORT_INTERVAL_MS + 1)
        assertEquals("a beacon each minute", 6, phone.sent.size)
        assertEquals("but a report only now and then", 2, phone.reported.size)

        // The phone dies. Ben opens the radar hours later.
        phone.isSuspended = true
        advanceTimeBy(5 * CrewFindKeys.HOUR_MS)
        val ben = Phone(this, ben)
        assertTrue(ben.getsReport(phone.reported.last(), null, START_MS + CrewFinder.REPORT_INTERVAL_MS))
        assertEquals(700, ben.lastSeen(ada)!!.sighting!!.location.latitudeMicrodegrees)
    }

    @Test
    fun `a share tells where they are now, not only where they were before it`() = runTest {
        val phone = Phone(this, ada).apply {
            known = KnownPosition(CrewFindPosition(100, 200, 12), ageMs = 4 * 60_000L)
            next = KnownPosition(CrewFindPosition(700, 200, 12), ageMs = 0)
            readingTakesMs = 20_000
            finder.start()
        }
        phone.radar.startSharing(crewID, CrewShareDuration.ONE_HOUR)
        advanceTimeBy(25_000)

        val far = Phone(this, ben)
        phone.reported.forEach { far.getsReport(it, null) }
        assertEquals(700, far.lastSeen(ada)!!.sighting!!.location.latitudeMicrodegrees)
        assertEquals("helpers do not skip it either", 2, phone.sent.map { it.second }.distinct().size)
    }

    @Test
    fun `a share that is stopped or over is forgotten, near and far`() = runTest {
        val phone = Phone(this, ada)
        val near = Phone(this, ben)
        val far = Phone(this, ben)
        phone.finder.start()
        phone.radar.startSharing(crewID, CrewShareDuration.ONE_HOUR)
        runCurrent()
        near.hears(phone.sent.single())
        far.getsReport(phone.reported.single(), null)
        assertTrue(near.lastSeen(ada) != null && far.lastSeen(ada) != null)

        advanceTimeBy(1_000)
        phone.radar.stopSharing(crewID)
        runCurrent()
        near.hears(phone.sent.last())
        far.getsReport(phone.reported.last(), null)
        assertEquals(2, phone.sent.size)
        assertNull(near.lastSeen(ada))
        assertNull(far.lastSeen(ada))
    }

    @Test
    fun `whoever may be found anyway is not forgotten after a share`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        assertTrue("others report it", phone.reported.isEmpty())
        phone.radar.startSharing(crewID, CrewShareDuration.ONE_HOUR)
        runCurrent()
        phone.radar.stopSharing(crewID)
        runCurrent()
        val near = Phone(this, ben)
        phone.sent.forEach { near.hears(it) }
        assertTrue(near.lastSeen(ada) != null)
        assertEquals(1, phone.reported.size)
    }

    @Test
    fun `whoever no longer wants to be found is forgotten, also by late reports`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val home = Phone(this, ben)
        val early = phone.sent.single()
        home.hears(early)
        assertTrue(home.lastSeen(ada) != null)

        advanceTimeBy(1_000)
        phone.finder.askToForget(crewID)
        home.getsReport(phone.sent.last().first, position = null)
        assertNull(home.lastSeen(ada))
        home.getsReport(early.first, CrewFindPosition(1, 1, 1), heardAtMs = START_MS)
        assertNull(home.lastSeen(ada))
    }

    @Test
    fun `whoever wants to be found again right away is not skipped`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        phone.finder.askToForget(crewID)
        phone.finder.sendBeacons(setOf(crewID))
        assertEquals("a sender each", 3, phone.sent.map { it.second }.distinct().size)
    }

    @Test
    fun `sender and key change with the hour`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val before = phone.sent.last()
        advanceTimeBy(CrewFindKeys.HOUR_MS)
        val after = phone.sent.last()
        assertNotEquals(before.second, after.second)
        assertNotEquals(
            CrewFindBeacon.publicKey(before.first)!!.hexEncodedString(),
            CrewFindBeacon.publicKey(after.first)!!.hexEncodedString()
        )
        // Someone who looks now still finds what was heard an hour ago.
        assertTrue(Phone(this, ben).getsReport(before.first, null, heardAtMs = START_MS))
    }

    @Test
    fun `a beacon played again later or from the future tells nothing`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val beacon = phone.sent.single().first
        val home = Phone(this, ben)
        advanceTimeBy(20 * 60_000)
        home.getsReport(beacon, CrewFindPosition(1, 1, 1))
        assertNull(home.lastSeen(ada))

        phone.clockSkewMs = 3 * 60_000
        phone.finder.askToForget(crewID)
        phone.finder.sendBeacons(setOf(crewID))
        home.getsReport(phone.sent.last().first, null)
        assertNull(home.lastSeen(ada))
    }

    @Test
    fun `blocked members, strangers and we ourselves do not appear`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val beacon = phone.sent.single()
        phone.hears(beacon)
        assertNull(phone.lastSeen(ada))

        val home = Phone(this, ben).apply { blocked += ada.fingerprint }
        home.hears(beacon)
        assertTrue(home.radar.pins.value.isEmpty())

        val stranger = Phone(this, TestPerson(3)).apply { store.wipe() }
        stranger.hears(beacon)
        assertTrue(stranger.radar.pins.value.isEmpty())
    }

    @Test
    fun `a member who missed a key change is still found, a removed one is not`() = runTest {
        val away = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val home = Phone(this, ben)
        val roster = listOf(ada.member(), ben.member())
        home.store.rotate(crewID, roster, listOf(ada.fingerprint), ben.fingerprint)
        assertTrue(home.getsReport(away.sent.single().first, null))
        assertTrue(home.lastSeen(ada) != null)

        val other = Phone(this, ben)
        val record = other.store.record(crewID)!!
        val without = record.group.copy(
            epoch = record.group.epoch + 1, members = listOf(ben.member()),
            creatorFingerprint = ben.fingerprint, adminFingerprints = listOf(ben.fingerprint)
        )
        other.store.update(crewID) { it.copy(group = without) }
        other.hears(away.sent.single())
        assertNull(other.lastSeen(ada))
    }

    @Test
    fun `last seen outlives a restart, but not its time`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val home = Phone(this, ben).apply { finder.start() }
        home.getsReport(phone.sent.single().first, CrewFindPosition(1_000, 2_000, 10))
        advanceTimeBy(10_000)
        val seen = home.lastSeen(ada)!!

        val restarted = Phone(this, ben, home.seenVault).apply { finder.start() }
        assertEquals(seen, restarted.lastSeen(ada))
        advanceTimeBy(24 * CrewFindKeys.HOUR_MS)
        assertNull(restarted.lastSeen(ada))
        assertTrue(CrewLastSeenSnapshot.decode(home.seenVault.bytes!!).isEmpty)
    }

    @Test
    fun `a panic wipe deletes it and nothing is sent or learned meanwhile`() = runTest {
        val phone = Phone(this, ada).apply { beFound(); finder.start() }
        runCurrent()
        val home = Phone(this, ben).apply { finder.start() }
        home.hears(phone.sent.single())
        advanceTimeBy(10_000)
        assertTrue(home.finder.wipe())
        assertNull(home.seenVault.bytes)

        home.radar.wipe()
        home.isSuspended = true
        home.hears(phone.sent.single())
        assertTrue(home.radar.pins.value.isEmpty())
        phone.isSuspended = true
        val sent = phone.sent.size
        advanceTimeBy(5 * CrewFinder.BEACON_INTERVAL_MS)
        assertEquals(sent, phone.sent.size)
    }

    @Test
    fun `beacons, reports, and position refreshes stop while a crew member is blocked`() = runTest {
        val phone = Phone(this, ada)
        phone.blocked += ben.fingerprint
        phone.beFound()
        phone.radar.startSharing(crewID, CrewShareDuration.ONE_HOUR)
        phone.finder.start()
        advanceTimeBy(2 * CrewFinder.BEACON_INTERVAL_MS)
        assertEquals(0, phone.refreshCount)
        assertTrue(phone.sent.isEmpty())
        assertTrue(phone.reported.isEmpty())
        assertFalse(phone.finder.canBroadcastTo(crewID))
        assertFalse(phone.finder.canBroadcastEpoch(crewID, phone.store.record(crewID)!!.group.epoch))
        assertFalse(phone.finder.canBroadcastEpoch(null, null))

        // Unblocking lets a location-bearing share report go out; stopping while blocked discards it
        // and queues a position-free forget report without broadcasting on mesh.
        phone.blocked.clear()
        phone.known = KnownPosition(CrewFindPosition(100, 200, 5), 0)
        advanceTimeBy(CrewFinder.BEACON_INTERVAL_MS)
        assertEquals(1, phone.sent.size)
        assertEquals(1, phone.reported.size)
        val far = Phone(this, ben)
        assertTrue(far.getsReport(phone.reported.single(), null))
        assertTrue(far.lastSeen(ada) != null)

        phone.blocked += ben.fingerprint
        phone.store.update(crewID) { it.copy(isFindable = false) }
        phone.radar.stopSharing(crewID)
        runCurrent()
        assertEquals(listOf(crewID), phone.discarded)
        assertEquals(1, phone.sent.size)
        assertEquals(2, phone.reported.size)
        assertTrue(far.getsReport(phone.reported.last(), null))
        assertNull(far.lastSeen(ada))
    }

    private companion object {
        /** 13 minutes into an hour. */
        const val START_MS = 1_700_000_000_000L
    }
}
