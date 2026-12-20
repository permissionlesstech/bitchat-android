package com.bitchat.android.groups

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
    fun `members who left, groups we left and a wipe take their pins with them`() = runTest {
        val store = store()
        store.record(group, "a", "member-a", CrewTelemetry(pin, null), now())
        store.record(group, "b", "member-b", CrewTelemetry(pin, null), now())
        store.record(otherGroup, "a", "member-a", CrewTelemetry(pin, null), now())
        store.setSharing(group, true)
        store.setSharing(otherGroup, true)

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
