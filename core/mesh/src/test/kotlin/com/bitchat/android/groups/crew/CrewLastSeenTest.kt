package com.bitchat.android.groups.crew

import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Coordinates are near 0°/0°. */
class CrewLastSeenTest {
    private var nowMs = 1_000_000L
    private val radar = CrewRadarStore(TestScope(), clock = { nowMs })
    private val crew = "group_a"
    private val member = "aa".repeat(32)

    private fun sighting(accuracy: Int, atMs: Long, latitude: Int = 0, expiresAtMs: Long = 9_000_000) = CrewSighting(
        CrewFindPosition(latitude, 0, accuracy).toLocation(), atMs, expiresAtMs, isOwn = false
    )

    private fun seen(atMs: Long, sighting: CrewSighting? = null, expiresAtMs: Long = 9_000_000) =
        CrewLastSeen(atMs, expiresAtMs, batteryPercent = 50, sighting = sighting)

    private fun live(location: CrewLocationBeacon) = CrewTelemetry(location = location, checkIn = null)

    private val pin get() = radar.pins.value[crew]?.get(member)

    @Test
    fun `of two reports from about the same time the more accurate counts, otherwise the later`() {
        val rough = sighting(200, 500_000)
        val fine = sighting(20, 480_000)
        val later = sighting(500, 700_000)
        assertEquals(fine, rough.betterOf(fine))
        assertEquals(fine, fine.betterOf(rough))
        assertEquals(later, fine.betterOf(later))
        assertEquals(later, later.betterOf(fine))
    }

    @Test
    fun `hearing someone without a place keeps the last one`() {
        radar.recordSeen(crew, member, "ada", seen(500_000, sighting(20, 500_000, latitude = 5)))
        radar.recordSeen(crew, member, "ada", seen(600_000))
        assertEquals(600_000L, pin!!.lastSeen!!.heardAtMs)
        assertEquals(500_000L, pin!!.placeAtMs)
        assertEquals(5, pin!!.place!!.latitudeMicrodegrees)
    }

    @Test
    fun `a live pin hides where they were seen, and is where they were seen once it expires`() {
        radar.recordSeen(crew, member, "ada", seen(500_000, sighting(20, 500_000, latitude = 5)))
        val location = CrewFindPosition(9, 0, 5).toLocation()
        radar.record(crew, member, "ada", live(location), nowMs)
        assertEquals(9, pin!!.place!!.latitudeMicrodegrees)
        assertFalse(pin!!.isPlaceLastSeen)

        nowMs += 60 * 60_000L
        radar.pruneExpired()
        assertEquals(9, pin!!.place!!.latitudeMicrodegrees)
        assertEquals("from when it was sent", 1_000_000L, pin!!.placeAtMs)
        assertTrue(pin!!.isPlaceLastSeen)
    }

    @Test
    fun `the last pin goes with a share that was stopped, or without a beacon that allows to keep it`() {
        val location = CrewFindPosition(9, 0, 5).toLocation()
        radar.recordSeen(crew, member, "ada", seen(900_000, sighting(20, 900_000)))
        radar.record(crew, member, "ada", live(location), nowMs)
        radar.forgetSeen(crew, member, nowMs + 1_000)
        // They want to be found again, which says nothing about where they were before.
        radar.recordSeen(crew, member, "ada", seen(nowMs + 2_000))
        val other = "bb".repeat(32)
        radar.record(crew, other, "ben", live(location), nowMs)

        nowMs += 60 * 60_000L
        radar.pruneExpired()
        assertTrue(pin!!.lastSeen != null)
        assertNull(pin!!.place)
        assertNull(radar.pins.value[crew]?.get(other))
    }

    @Test
    fun `it expires, the place first if that is due earlier`() {
        radar.recordSeen(crew, member, "ada", seen(500_000, sighting(20, 500_000, expiresAtMs = 1_100_000), 1_200_000))
        nowMs = 1_100_000
        radar.pruneExpired()
        assertNull(pin!!.place)
        nowMs = 1_200_000
        radar.pruneExpired()
        assertNull(pin)
    }

    @Test
    fun `forgetting keeps the live pin and refuses older reports only`() {
        radar.record(crew, member, "ada", live(CrewFindPosition(9, 0, 5).toLocation()), nowMs)
        radar.recordSeen(crew, member, "ada", seen(500_000, sighting(20, 500_000)))
        radar.forgetSeen(crew, member, 600_000)
        assertNull(pin!!.lastSeen)
        assertEquals(9, pin!!.place!!.latitudeMicrodegrees)

        radar.recordSeen(crew, member, "ada", seen(600_000))
        assertNull(pin!!.lastSeen)
        radar.recordSeen(crew, member, "ada", seen(600_001))
        assertEquals(600_001L, pin!!.lastSeen!!.heardAtMs)
    }

    @Test
    fun `a snapshot reads back, without members who have left`() {
        val other = "bb".repeat(32)
        radar.recordSeen(crew, member, "ada", seen(500_000, sighting(20, 500_000, latitude = -7)))
        radar.recordSeen(crew, other, "ben", seen(500_000))
        radar.forgetSeen("group_b", other, 700_000)
        val snapshot = radar.lastSeenSnapshot()
        assertEquals(snapshot, CrewLastSeenSnapshot.decode(snapshot.encode()))

        val restored = CrewRadarStore(TestScope(), clock = { nowMs })
        restored.restoreLastSeen(snapshot) { _, fingerprint -> "ada".takeIf { fingerprint == member } }
        assertEquals(setOf(member), restored.pins.value.getValue(crew).keys)
        assertEquals(pin, restored.pins.value.getValue(crew).getValue(member))
    }

    @Test
    fun `a broken file or entry is skipped`() {
        assertTrue(CrewLastSeenSnapshot.decode("{".toByteArray()).isEmpty)
        val snapshot = CrewLastSeenSnapshot.decode(
            """{"seen":[{"group":"a"},{"group":"a","member":"b","heardAt":1,"expiresAt":2}]}""".toByteArray()
        )
        assertEquals(CrewLastSeen(1, 2, null, null), snapshot.seen.getValue("a").getValue("b"))
    }

    @Test
    fun `the radar centers on someone live before someone seen a while ago`() {
        radar.recordSeen(crew, member, "ada", seen(500_000, sighting(20, 500_000)))
        val away = radar.pins.value.getValue(crew).values.toList()
        assertEquals(member, (CrewRadarCenter.choose("me", away, null) as CrewRadarCenter.Member).pin.fingerprint)

        val other = "bb".repeat(32)
        radar.record(crew, other, "ben", live(CrewFindPosition(9, 0, 5).toLocation()), nowMs)
        val both = radar.pins.value.getValue(crew).values.toList()
        assertEquals(other, (CrewRadarCenter.choose("me", both, null) as CrewRadarCenter.Member).pin.fingerprint)
    }
}
