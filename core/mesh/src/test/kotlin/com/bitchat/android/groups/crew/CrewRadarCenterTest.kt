package com.bitchat.android.groups.crew

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic coordinates near 0°/0° and on the antimeridian only. */
class CrewRadarCenterTest {
    private val me = "a".repeat(64)

    private fun pin(
        fingerprint: String,
        latitude: Double? = null,
        longitude: Double? = null,
        status: CrewCheckInStatus? = null,
        checkInAtMs: Long = 0
    ) = CrewMemberPin(
        fingerprint = fingerprint,
        nickname = "member-${fingerprint.first()}",
        location = latitude?.let {
            CrewTimed(CrewLocationBeacon.of(it, longitude!!)!!, sentAtMs = 0, expiresAtMs = Long.MAX_VALUE)
        },
        checkIn = status?.let {
            CrewTimed(CrewCheckInPayload(it), sentAtMs = checkInAtMs, expiresAtMs = Long.MAX_VALUE)
        },
        updatedAtMs = 0
    )

    private val maple = pin("b".repeat(64), 0.001, 0.0)
    private val cedar = pin("c".repeat(64), 0.0, 0.002)

    @Test
    fun `only someone else on the radar calls for our position`() {
        fun isNeeded(vararg pins: CrewMemberPin) =
            CrewRadarStore.isSomeoneElseLocated(pins.associateBy { it.fingerprint }, me)

        assertTrue(isNeeded(pin(me, 0.0, 0.0), maple))
        assertFalse(isNeeded(pin(me, 0.0, 0.0)))
        val seenAt = CrewSighting(CrewLocationBeacon.of(0.0, 0.001)!!, atMs = 0, expiresAtMs = 1, isOwn = true)
        val lost = pin("d".repeat(64)).copy(lastSeen = CrewLastSeen(0, 1, batteryPercent = null, sighting = seenAt))
        assertTrue(isNeeded(lost))
        assertFalse(isNeeded(lost.copy(lastSeen = lost.lastSeen!!.copy(sighting = null))))
        assertFalse(isNeeded(pin("d".repeat(64), status = CrewCheckInStatus.SOS)))
        assertFalse(CrewRadarStore.isSomeoneElseLocated(null, me))
    }

    @Test
    fun `our own pin comes first`() {
        val center = CrewRadarCenter.choose(
            me,
            listOf(maple, pin(me, 0.0005, 0.0005)),
            localPosition = CrewLocationBeacon.of(0.0, 0.0)
        )
        assertTrue(center is CrewRadarCenter.Self && center.isShared)
        assertEquals(0.0005, center!!.latitude, 1e-9)
    }

    @Test
    fun `without a pin, our position on this device centers the radar but is not shared`() {
        val center = CrewRadarCenter.choose(me, listOf(maple), CrewLocationBeacon.of(0.0, 0.0))
        assertTrue(center is CrewRadarCenter.Self)
        assertFalse((center as CrewRadarCenter.Self).isShared)
    }

    @Test
    fun `a check-in of ours without a location does not count as a position`() {
        val center = CrewRadarCenter.choose(me, listOf(pin(me, status = CrewCheckInStatus.SAFE), maple), null)
        assertTrue(center is CrewRadarCenter.Member)
    }

    @Test
    fun `without a position of ours, an SOS comes before need help, then the latest`() {
        val needHelp = pin("d".repeat(64), 0.003, 0.0, CrewCheckInStatus.NEED_HELP, checkInAtMs = 30)
        val oldSos = pin("e".repeat(64), 0.004, 0.0, CrewCheckInStatus.SOS, checkInAtMs = 10)
        val newSos = pin("f".repeat(64), 0.005, 0.0, CrewCheckInStatus.SOS, checkInAtMs = 20)

        val center = CrewRadarCenter.choose(me, listOf(maple, needHelp, oldSos, newSos, cedar), null)
        assertEquals(newSos.fingerprint, (center as CrewRadarCenter.Member).pin.fingerprint)

        val onlyNeedHelp = CrewRadarCenter.choose(me, listOf(maple, needHelp, cedar), null)
        assertEquals(needHelp.fingerprint, (onlyNeedHelp as CrewRadarCenter.Member).pin.fingerprint)
    }

    @Test
    fun `someone asking for help without a location is not the center`() {
        val sos = pin("d".repeat(64), status = CrewCheckInStatus.SOS)
        assertTrue(CrewRadarCenter.choose(me, listOf(maple, sos, cedar), null) is CrewRadarCenter.Middle)
    }

    @Test
    fun `a lone located member is the center`() {
        val center = CrewRadarCenter.choose(me, listOf(maple, pin("d".repeat(64))), null)
        assertEquals(maple.fingerprint, (center as CrewRadarCenter.Member).pin.fingerprint)
    }

    @Test
    fun `otherwise the middle of the located members`() {
        val center = CrewRadarCenter.choose(me, listOf(maple, cedar), null) as CrewRadarCenter.Middle
        assertEquals(0.0005, center.latitude, 1e-6)
        assertEquals(0.001, center.longitude, 1e-6)
    }

    @Test
    fun `the middle also works across the antimeridian`() {
        val east = pin("d".repeat(64), 0.0, 179.999)
        val west = pin("e".repeat(64), 0.0, -179.999)
        val center = CrewRadarCenter.choose(me, listOf(east, west), null) as CrewRadarCenter.Middle
        assertEquals(180.0, kotlin.math.abs(center.longitude), 1e-6)
        assertEquals(0.0, center.latitude, 1e-6)
    }

    @Test
    fun `no center while no one is located`() {
        assertNull(CrewRadarCenter.choose(me, listOf(pin("d".repeat(64), status = CrewCheckInStatus.SAFE)), null))
        assertNull(CrewRadarCenter.choose(me, emptyList(), null))
    }
}
