package com.bitchat.android.groups.crew

import com.bitchat.android.groups.activePins
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic coordinates near 0°/0° only. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrewRadarStoreTest {
    private val group = "group_" + "ab".repeat(16)
    private val otherGroup = "group_" + "cd".repeat(16)
    private val pin = CrewLocationBeacon.of(0.0001, 0.0002, ttlSeconds = 600)!!
    private val movedPin = CrewLocationBeacon.of(0.0003, 0.0002, ttlSeconds = 600)!!
    private val safe = CrewCheckInPayload(CrewCheckInStatus.SAFE, 60)
    private val sos = CrewCheckInPayload(CrewCheckInStatus.SOS)

    private fun TestScope.store() = CrewRadarStore(backgroundScope) { testScheduler.currentTime }

    private fun TestScope.now() = testScheduler.currentTime

    @Test
    fun `a newer update replaces an older one and never the other way round`() = runTest {
        val store = store()
        advanceTimeBy(10_000)
        store.record(group, "a", "member-a", CrewTelemetry(pin, null), now())
        store.record(group, "a", "member-a", CrewTelemetry(movedPin, null), now() + 1)
        store.record(group, "a", "member-a", CrewTelemetry(pin, null), now() - 5_000)
        assertEquals(movedPin, store.activePins(group).single().location?.value)
    }

    @Test
    fun `recording tells whether it brought the member's latest check-in`() = runTest {
        val store = store()
        advanceTimeBy(CrewRadarStore.CHECK_IN_TTL_MS + 10_000)
        fun record(telemetry: CrewTelemetry, atMs: Long) = store.record(group, "a", "member-a", telemetry, atMs)

        assertFalse(record(CrewTelemetry(null, sos), now() - CrewRadarStore.CHECK_IN_TTL_MS))
        assertTrue(record(CrewTelemetry(null, safe), now() - 1_000))
        assertFalse(record(CrewTelemetry(pin, null), now()))
        assertFalse(record(CrewTelemetry(movedPin, sos), now() - 2_000))
        assertTrue(record(CrewTelemetry(null, sos), now()))
    }

    @Test
    fun `a pin and a check-in merge, each with its own age`() = runTest {
        val store = store()
        advanceTimeBy(10_000)
        store.record(group, "a", "member-a", CrewTelemetry(pin, null), now())
        advanceTimeBy(1_000)
        store.record(group, "a", "member-a", CrewTelemetry(null, safe), now())
        val merged = store.activePins(group).single()
        assertEquals(pin, merged.location?.value)
        assertEquals(safe, merged.checkIn?.value)
        assertEquals(10_000L, merged.location?.sentAtMs)
        assertEquals(11_000L, merged.checkIn?.sentAtMs)
        assertEquals(60, merged.batteryPercent)
    }

    @Test
    fun `an out-of-order check-in is not dropped by a newer live pin, and an older pin does not overwrite a newer one`() = runTest {
        val store = store()
        advanceTimeBy(20_000)
        // Live pin arrives first at t = 20s.
        store.record(group, "a", "member-a-new", CrewTelemetry(movedPin, null), 20_000)
        // Earlier SOS check-in (with an older pin) arrives late at t = 15s.
        store.record(group, "a", "member-a-old", CrewTelemetry(pin, sos), 15_000)

        val merged = store.activePins(group).single()
        assertEquals(movedPin, merged.location?.value)
        assertEquals(20_000L, merged.location?.sentAtMs)
        assertEquals(sos, merged.checkIn?.value)
        assertEquals(15_000L, merged.checkIn?.sentAtMs)
        assertEquals("member-a-new", merged.nickname)
        assertEquals(20_000L, merged.updatedAtMs)

        // A newer Safe check-in replaces SOS; an older replayed SOS is then ignored.
        store.record(group, "a", "member-a-new", CrewTelemetry(null, safe), 18_000)
        assertEquals(safe, store.activePins(group).single().checkIn?.value)
        store.record(group, "a", "member-a-old", CrewTelemetry(null, sos), 16_000)
        assertEquals(safe, store.activePins(group).single().checkIn?.value)
    }

    @Test
    fun `a pin expires after its lifetime and a check-in after 30 minutes, without being read`() = runTest {
        val store = store()
        store.record(group, "a", "member-a", CrewTelemetry(pin, sos), now())
        runCurrent()
        advanceTimeBy(600_000 - 1)
        runCurrent()
        assertEquals(pin, store.pins.value[group]?.get("a")?.location?.value)

        advanceTimeBy(2)
        runCurrent()
        val left = store.pins.value[group]?.get("a")
        assertNull(left?.location)
        assertEquals(sos, left?.checkIn?.value)

        advanceTimeBy(CrewRadarStore.CHECK_IN_TTL_MS)
        runCurrent()
        assertTrue(store.pins.value.isEmpty())
    }

    @Test
    fun `a call for help that ran out while the phone slept ends soon after it wakes`() = runTest {
        var sleptMs = 0L
        val store = CrewRadarStore(backgroundScope) { testScheduler.currentTime + sleptMs }
        store.record(group, "a", "member-a", CrewTelemetry(null, sos), now())
        runCurrent()

        sleptMs = CrewRadarStore.CHECK_IN_TTL_MS
        advanceTimeBy(30_001)
        runCurrent()

        assertTrue(store.pins.value.isEmpty())
    }

    @Test
    fun `what had expired before it arrived is not kept`() = runTest {
        val store = store()
        advanceTimeBy(CrewRadarStore.CHECK_IN_TTL_MS + 1)
        store.record(group, "a", "member-a", CrewTelemetry(pin, safe), 0)
        assertTrue(store.pins.value.isEmpty())
        assertTrue(store.activePins(group).isEmpty())
    }

    @Test
    fun `a later expiry does not delay an earlier one`() = runTest {
        val store = store()
        val longPin = CrewLocationBeacon.of(0.0, 0.0, ttlSeconds = 1800)!!
        store.record(group, "a", "member-a", CrewTelemetry(longPin, null), now())
        store.record(group, "b", "member-b", CrewTelemetry(pin, null), now())
        advanceTimeBy(600_001)
        runCurrent()
        assertEquals(setOf("a"), store.pins.value[group]?.keys)
    }

    @Test
    fun `a share lasts for its duration, or until stopped`() = runTest {
        val store = store()
        store.startSharing(group, CrewShareDuration.THREE_HOURS)
        store.startSharing(otherGroup, CrewShareDuration.UNTIL_STOPPED)
        assertEquals(now() + 3 * 60 * 60_000L, store.sharing.value[group]?.untilMs)
        assertEquals(CrewShareDuration.THREE_HOURS, store.sharing.value[group]?.duration)
        assertNull(store.sharing.value[otherGroup]?.untilMs)

        advanceTimeBy(3 * 60 * 60_000L - 1)
        assertTrue(store.isSharing(group))
        advanceTimeBy(1)
        // Past its end a share no longer counts, even before it is cleaned up.
        assertFalse(store.isSharing(group))
        store.endExpiredShares()
        assertEquals(setOf(otherGroup), store.sharing.value.keys)

        advanceTimeBy(24 * 60 * 60_000L)
        store.endExpiredShares()
        assertTrue(store.isSharing(otherGroup))
        store.stopSharing(otherGroup)
        assertTrue(store.sharing.value.isEmpty())
    }

    @Test
    fun `starting again while sharing sets a new end from now`() = runTest {
        val store = store()
        store.startSharing(group, CrewShareDuration.THREE_HOURS)
        advanceTimeBy(5 * 60_000L)
        store.startSharing(group, CrewShareDuration.EIGHT_HOURS)
        assertEquals(now() + 8 * 60 * 60_000L, store.sharing.value[group]?.untilMs)
    }

    @Test
    fun `members who left, groups we left and a wipe take their pins with them`() = runTest {
        val store = store()
        store.record(group, "a", "member-a", CrewTelemetry(pin, null), now())
        store.record(group, "b", "member-b", CrewTelemetry(pin, null), now())
        store.record(otherGroup, "a", "member-a", CrewTelemetry(pin, null), now())
        store.startSharing(group, CrewShareDuration.ONE_HOUR)
        store.startSharing(otherGroup, CrewShareDuration.UNTIL_STOPPED)

        store.retainMembers(group, setOf("a"))
        assertEquals(setOf("a"), store.pins.value[group]?.keys)

        store.removeGroup(group)
        assertNull(store.pins.value[group])
        assertFalse(store.isSharing(group))
        assertTrue(store.isSharing(otherGroup))

        store.wipe()
        assertTrue(store.pins.value.isEmpty())
        assertTrue(store.sharing.value.isEmpty())
    }

    @Test
    fun `distance and direction are computed offline`() {
        // 0.001° of latitude or of longitude at the equator is about 111 m.
        val east = CrewGeo.relativeVector(0.0, 0.0, 0.0, 0.001)
        assertEquals(111.19, east.distanceMeters, 0.01)
        assertEquals(90.0, east.bearingDegrees, 0.001)
        assertEquals(CrewCardinal.E, east.cardinal)

        assertEquals(CrewCardinal.N, CrewGeo.relativeVector(0.0, 0.0, 0.001, 0.0).cardinal)
        assertEquals(CrewCardinal.SW, CrewGeo.relativeVector(0.0, 0.0, -0.001, -0.001).cardinal)
        assertEquals(CrewCardinal.NW, CrewGeo.relativeVector(0.0, 0.0, 0.001, -0.0005).cardinal)
        assertEquals(0.0, CrewGeo.relativeVector(0.0, 0.0, 0.0, 0.0).distanceMeters, 0.0)
    }
}
