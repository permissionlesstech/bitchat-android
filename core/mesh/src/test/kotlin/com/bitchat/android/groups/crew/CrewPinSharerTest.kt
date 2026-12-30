package com.bitchat.android.groups.crew

import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.geohash.LocationProvider
import com.bitchat.android.groups.CrewPinDispatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Synthetic coordinates near 0°/0° only. No real location is read. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CrewPinSharerTest {
    private val group = "group_" + "ab".repeat(16)
    private val otherGroup = "group_" + "cd".repeat(16)
    private val provider = FakeLocationProvider()
    private var hasPermission = true
    private var groupTakesPins = true
    private var relaysTakePins = true
    private var isRadarShown = false
    private val sent = mutableListOf<Sent>()

    private class Sent(val conversationID: String, val pin: CrewLocationBeacon, val viaRelays: Boolean, val atMs: Long)

    private class Crew(val radar: CrewRadarStore, val locator: CrewPinLocator, val sharer: CrewPinSharer)

    private fun TestScope.crew(
        wallClock: () -> Long = { testScheduler.currentTime },
        monoClock: () -> Long = { testScheduler.currentTime }
    ): Crew {
        val radar = CrewRadarStore(backgroundScope, wallClock)
        val locator = CrewPinLocator(
            ApplicationProvider.getApplicationContext(),
            providerFactory = { isAllowed -> provider.also { it.isAllowed = isAllowed } },
            elapsedRealtimeMs = monoClock,
            hasPermission = { hasPermission },
            isSystemLocationOn = { true }
        )
        val sharer = CrewPinSharer(
            scope = backgroundScope,
            radar = radar,
            locator = { locator },
            prepareAccess = { locator.setAllowed(radar.sharing.value.isNotEmpty()) },
            batteryPercent = { 70 },
            send = { conversationID, pin, viaRelays ->
                if (groupTakesPins) sent += Sent(conversationID, pin, viaRelays, wallClock())
                CrewPinDispatch(
                    accepted = groupTakesPins,
                    sentOverRelays = groupTakesPins && viaRelays && relaysTakePins
                )
            },
            clock = wallClock,
            monotonicClock = monoClock,
            needsPrecision = { isRadarShown }
        )
        return Crew(radar, locator, sharer)
    }

    private fun TestScope.fixNow(lat: Double = 0.0001, accuracyMeters: Float = 5f) = Location("synthetic").apply {
        latitude = lat
        longitude = -0.0002
        accuracy = accuracyMeters
        elapsedRealtimeNanos = testScheduler.currentTime * 1_000_000
    }

    /** Starts sharing and answers the first fix right away. */
    private fun TestScope.start(crew: Crew, vararg groups: String, duration: CrewShareDuration) {
        groups.forEach { crew.radar.startSharing(it, duration) }
        runCurrent()
        provider.answer(fixNow())
        runCurrent()
    }

    /** Moves on [ms] while the device reports a fix as often as it does on the way. */
    private fun TestScope.walk(ms: Long) {
        var left = ms
        while (left > 0) {
            provider.update(fixNow())
            val step = minOf(CrewPinSharer.UPDATE_INTERVAL_MS, left)
            advanceTimeBy(step)
            runCurrent()
            left -= step
        }
    }

    @Test
    fun `a share sends a pin at once, then every thirty seconds, and over the relays every sixty`() = runTest {
        val crew = crew()
        start(crew, group, duration = CrewShareDuration.ONE_HOUR)
        walk(120_000)

        assertEquals((0..4).map { it * 30_000L }, sent.map { it.atMs })
        assertEquals(
            listOf(true, false, true, false, true),
            sent.map { it.viaRelays }
        )
        assertEquals(CrewShareHealth.LIVE, crew.sharer.health.value)
        assertEquals(CrewPinSharer.PIN_TTL_SECONDS, sent.last().pin.ttlSeconds)
        assertEquals(70, sent.last().pin.batteryPercent)
        assertEquals(1, provider.updateRequests)
    }

    @Test
    fun `whoever stays put is read and sent less often, and follows at once when they set off`() = runTest {
        val crew = crew()
        start(crew, group, duration = CrewShareDuration.ONE_HOUR)
        walk(CrewStillness.STILL_AFTER_MS)
        assertEquals(CrewPinSharer.UPDATE_INTERVAL_MS, provider.intervalMs)

        walk(CrewPinSharer.UPDATE_INTERVAL_MS)
        assertEquals(CrewPinSharer.STILL_INTERVAL_MS, provider.intervalMs)
        val stillFrom = sent.size
        repeat(4) {
            advanceTimeBy(CrewPinSharer.STILL_INTERVAL_MS)
            provider.update(fixNow())
            runCurrent()
        }
        val still = sent.drop(stillFrom - 1)
        assertTrue(still.zipWithNext().all { (a, b) -> b.atMs - a.atMs == CrewPinSharer.STILL_INTERVAL_MS })
        assertTrue("the relays get each of them", still.drop(1).all { it.viaRelays })
        assertEquals(CrewShareHealth.LIVE, crew.sharer.health.value)

        // About 110 meters on, reported before the next one is due. The pin waits for the GPS.
        advanceTimeBy(20_000)
        val before = sent.size
        provider.update(fixNow(lat = 0.0010, accuracyMeters = 40f))
        runCurrent()
        assertFalse(provider.savePower)
        assertEquals(before, sent.size)
        advanceTimeBy(5_000)
        provider.update(fixNow(lat = 0.0011))
        runCurrent()
        assertEquals(before + 1, sent.size)
        assertEquals(0.0011, sent.last().pin.latitude, 1e-9)
        assertEquals(CrewPinSharer.UPDATE_INTERVAL_MS, provider.intervalMs)
    }

    /** Shares until we count as staying in one place. */
    private fun TestScope.settle(crew: Crew) {
        start(crew, group, duration = CrewShareDuration.UNTIL_STOPPED)
        walk(CrewStillness.STILL_AFTER_MS + CrewPinSharer.UPDATE_INTERVAL_MS)
    }

    @Test
    fun `whoever stays put is not located by GPS, and their pin stays where it was`() = runTest {
        val crew = crew()
        start(crew, group, duration = CrewShareDuration.UNTIL_STOPPED)
        walk(CrewStillness.STILL_AFTER_MS)
        assertFalse(provider.savePower)
        walk(CrewPinSharer.UPDATE_INTERVAL_MS)
        assertTrue(provider.savePower)

        val settled = sent.size
        repeat(10) {
            advanceTimeBy(CrewPinSharer.STILL_INTERVAL_MS)
            provider.update(fixNow(lat = 0.0004, accuracyMeters = 50f))
            runCurrent()
        }
        assertTrue(provider.savePower)
        assertTrue(sent.size >= settled + 9)
        assertTrue(sent.all { it.pin.latitude == sent.first().pin.latitude && it.pin.accuracyMeters == 5 })
        assertTrue(sent.zipWithNext().all { (a, b) -> b.atMs - a.atMs <= CrewPinSharer.STILL_INTERVAL_MS })
        assertEquals(CrewShareHealth.LIVE, crew.sharer.health.value)
    }

    @Test
    fun `without usable rough fixes the GPS takes over again, until we have moved`() = runTest {
        val crew = crew()
        settle(crew)
        assertTrue(provider.savePower)

        // One from a far cell tower tells nothing. The last precise one is 30 seconds old by now.
        advanceTimeBy(CrewPinSharer.STILL_INTERVAL_MS - 5_000)
        provider.update(fixNow(lat = 0.01, accuracyMeters = 1_500f))
        runCurrent()
        assertTrue(provider.savePower)
        advanceTimeBy(5_000)
        runCurrent()
        assertFalse(provider.savePower)
        assertEquals(CrewPinSharer.STILL_INTERVAL_MS, provider.intervalMs)

        val before = sent.size
        provider.update(fixNow())
        runCurrent()
        assertEquals(before + 1, sent.size)
        repeat(5) {
            advanceTimeBy(CrewPinSharer.STILL_INTERVAL_MS)
            provider.update(fixNow())
            runCurrent()
        }
        assertFalse(provider.savePower)
        assertEquals(CrewShareHealth.LIVE, crew.sharer.health.value)
    }

    @Test
    fun `the GPS stays on while a radar needs our position`() = runTest {
        isRadarShown = true
        val crew = crew()
        settle(crew)
        assertEquals(CrewPinSharer.STILL_INTERVAL_MS, provider.intervalMs)
        assertFalse(provider.savePower)

        isRadarShown = false
        advanceTimeBy(CrewPinSharer.STILL_INTERVAL_MS)
        provider.update(fixNow())
        runCurrent()
        assertTrue(provider.savePower)
    }

    @Test
    fun `every sharing group gets each pin`() = runTest {
        val crew = crew()
        start(crew, group, otherGroup, duration = CrewShareDuration.ONE_HOUR)
        walk(30_000)

        assertEquals(listOf(group, otherGroup, group, otherGroup), sent.map { it.conversationID })
    }

    @Test
    fun `a share ends on time, its last pins expire with it and nothing goes out after`() = runTest {
        val crew = crew()
        start(crew, group, duration = CrewShareDuration.ONE_HOUR)
        walk(65 * 60_000L)

        assertTrue(sent.isNotEmpty())
        assertTrue(sent.all { it.atMs < 60 * 60_000L })
        // A pin never outlives the share by more than the shortest lifetime receivers accept.
        sent.forEach { assertTrue(it.atMs + it.pin.ttlSeconds * 1000L <= 61 * 60_000L) }
        assertTrue(crew.radar.sharing.value.isEmpty())
        assertEquals(CrewShareHealth.IDLE, crew.sharer.health.value)
        assertTrue(provider.updateRemovals > 0)
    }

    @Test
    fun `until stopped shares past eight hours, until the user stops`() = runTest {
        val crew = crew()
        start(crew, group, duration = CrewShareDuration.UNTIL_STOPPED)
        advanceTimeBy(9 * 60 * 60_000L)
        // Still in the same place, so the next one takes longer.
        walk(CrewPinSharer.STILL_INTERVAL_MS)
        assertEquals(9 * 60 * 60_000L + CrewPinSharer.STILL_INTERVAL_MS, sent.last().atMs)

        crew.radar.stopSharing(group)
        val count = sent.size
        walk(60_000)
        assertEquals(count, sent.size)
        assertEquals(CrewShareHealth.IDLE, crew.sharer.health.value)
    }

    @Test
    fun `without a recent fix no pin goes out and the user is told`() = runTest {
        val crew = crew()
        crew.radar.startSharing(group, CrewShareDuration.ONE_HOUR)
        runCurrent()
        assertEquals(CrewShareHealth.LOCATING, crew.sharer.health.value)

        advanceTimeBy(CrewPinLocator.FIX_TIMEOUT_MS + CrewPinSharer.UPDATE_INTERVAL_MS)
        runCurrent()
        assertTrue(sent.isEmpty())
        assertEquals(CrewShareHealth.NO_FIX, crew.sharer.health.value)

        // One update is sent while it is recent, but not once it is older than a minute and a half.
        val fixAtMs = testScheduler.currentTime
        provider.update(fixNow())
        advanceTimeBy(CrewPinSharer.MAX_PIN_FIX_AGE_MS + 2 * CrewPinSharer.UPDATE_INTERVAL_MS)
        runCurrent()
        assertTrue(sent.isNotEmpty())
        assertTrue(sent.all { it.atMs - fixAtMs <= CrewPinSharer.MAX_PIN_FIX_AGE_MS })
        assertEquals(CrewShareHealth.NO_FIX, crew.sharer.health.value)
    }

    @Test
    fun `without the permission nothing is read and the user is told`() = runTest {
        hasPermission = false
        val crew = crew()
        crew.radar.startSharing(group, CrewShareDuration.ONE_HOUR)
        runCurrent()
        advanceTimeBy(CrewPinSharer.UPDATE_INTERVAL_MS)
        runCurrent()

        assertEquals(CrewShareHealth.UNAVAILABLE, crew.sharer.health.value)
        assertEquals(0, provider.requests)
        assertEquals(0, provider.updateRequests)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a pin no group takes is reported`() = runTest {
        groupTakesPins = false
        val crew = crew()
        start(crew, group, duration = CrewShareDuration.ONE_HOUR)
        assertEquals(CrewShareHealth.NOT_SENT, crew.sharer.health.value)
    }

    @Test
    fun `starting a share reuses a fresh fix already on the locator without waiting`() = runTest {
        val crew = crew()
        crew.locator.setAllowed(true)
        crew.locator.startUpdates(CrewPinSharer.UPDATE_INTERVAL_MS)
        provider.update(fixNow())
        assertEquals(0, provider.requests)

        crew.radar.startSharing(group, CrewShareDuration.ONE_HOUR)
        runCurrent()
        assertEquals(0, provider.requests)
        assertEquals(1, sent.size)
        assertEquals(CrewShareHealth.LIVE, crew.sharer.health.value)
    }

    @Test
    fun `a pin lives three minutes at most, never past its share, and at least one minute`() {
        val nowMs = 1_000_000L
        assertEquals(180, CrewPinSharer.pinTtlSeconds(CrewShare(CrewShareDuration.UNTIL_STOPPED, null), nowMs))
        assertEquals(180, CrewPinSharer.pinTtlSeconds(CrewShare(CrewShareDuration.ONE_HOUR, nowMs + 3_600_000), nowMs))
        assertEquals(90, CrewPinSharer.pinTtlSeconds(CrewShare(CrewShareDuration.ONE_HOUR, nowMs + 89_001), nowMs))
        assertEquals(60, CrewPinSharer.pinTtlSeconds(CrewShare(CrewShareDuration.ONE_HOUR, nowMs + 10_000), nowMs))
        assertFalse(CrewShare(CrewShareDuration.ONE_HOUR, nowMs).isActiveAt(nowMs))
    }

    @Test
    fun `offline relays do not burn the relay cooldown`() = runTest {
        relaysTakePins = false
        val crew = crew()
        start(crew, group, duration = CrewShareDuration.ONE_HOUR)
        assertEquals(listOf(true), sent.map { it.viaRelays })

        // Relays reconnect before the next update, which must go to them instead of waiting 60s.
        relaysTakePins = true
        walk(30_000)
        assertEquals(listOf(true, true), sent.map { it.viaRelays })

        // They accepted at t=30s, so t=60s skips them and t=90s does not.
        walk(60_000)
        assertEquals(listOf(true, true, false, true), sent.map { it.viaRelays })
    }

    @Test
    fun `backward wall-clock jump does not pause relay pin sends`() = runTest {
        var wallOffsetMs = 1_000_000L
        val crew = crew(
            wallClock = { testScheduler.currentTime + wallOffsetMs },
            monoClock = { testScheduler.currentTime }
        )
        start(crew, group, duration = CrewShareDuration.ONE_HOUR)
        assertEquals(listOf(true), sent.map { it.viaRelays })

        // Simulate NTP pulling wall clock backward by 5 minutes while monotonic clock advances 60s.
        wallOffsetMs -= 5 * 60_000L
        walk(60_000)

        assertEquals(listOf(true, false, true), sent.map { it.viaRelays })
    }

    @Test
    fun `fix update wakes sharer immediately when monotonic clock advances during CPU sleep`() = runTest {
        var monoOffsetMs = 0L
        val crew = crew(
            wallClock = { testScheduler.currentTime + monoOffsetMs },
            monoClock = { testScheduler.currentTime + monoOffsetMs }
        )
        start(crew, group, duration = CrewShareDuration.ONE_HOUR)
        assertEquals(1, sent.size)

        // Simulate 35 seconds of CPU deep sleep: coroutine delay clock (testScheduler) barely
        // moved (+1s), while elapsedRealtime advanced by 35s and GPS delivered a wakeup fix.
        monoOffsetMs += 35_000L
        advanceTimeBy(1_000L)
        val wokeFix = Location("synthetic").apply {
            latitude = 0.0002
            longitude = -0.0003
            accuracy = 5f
            elapsedRealtimeNanos = (testScheduler.currentTime + monoOffsetMs) * 1_000_000
        }
        provider.update(wokeFix)
        runCurrent()

        assertEquals(
            "Location callback must wake CrewPinSharer immediately without waiting for paused delay",
            2,
            sent.size
        )
    }

    @Test
    fun `shouldAcceptFix rejects coarse network fix while recent GPS fix is fresh and allows indoor fallback`() {
        val gpsFix = CrewFix(
            latitude = 0.0001,
            longitude = -0.0002,
            accuracyMeters = 5f,
            elapsedRealtimeMs = 10_000L
        )
        val coarseNetworkImmediatelyAfter = CrewFix(
            latitude = 0.0010,
            longitude = -0.0010,
            accuracyMeters = 120f,
            elapsedRealtimeMs = 11_000L
        )
        val olderFix = CrewFix(
            latitude = 0.0001,
            longitude = -0.0002,
            accuracyMeters = 3f,
            elapsedRealtimeMs = 9_000L
        )
        val slightGpsDrift = CrewFix(
            latitude = 0.00015,
            longitude = -0.00025,
            accuracyMeters = 8f,
            elapsedRealtimeMs = 16_000L
        )
        val indoorNetworkAfterStale = CrewFix(
            latitude = 0.0005,
            longitude = -0.0005,
            accuracyMeters = 40f,
            elapsedRealtimeMs = 10_000L + CrewPinLocator.COARSE_SUPERSEDE_AGE_MS
        )

        assertFalse(CrewPinLocator.shouldAcceptFix(gpsFix, coarseNetworkImmediatelyAfter))
        assertFalse(CrewPinLocator.shouldAcceptFix(gpsFix, olderFix))
        assertTrue(CrewPinLocator.shouldAcceptFix(gpsFix, slightGpsDrift))
        assertTrue(CrewPinLocator.shouldAcceptFix(gpsFix, indoorNetworkAfterStale))
    }

    private class FakeLocationProvider : LocationProvider {
        var requests = 0
        var updateRequests = 0
        var updateRemovals = 0
        var intervalMs = 0L
        var savePower = false
        var isAllowed: () -> Boolean = { false }
        private var pending: ((Location?) -> Unit)? = null
        private var updates: ((Location) -> Unit)? = null

        /** Like the real providers, answers nothing while consent is missing. */
        fun answer(location: Location?) {
            pending?.invoke(location?.takeIf { isAllowed() })
            pending = null
        }

        fun update(location: Location) {
            if (isAllowed()) updates?.invoke(location)
        }

        override fun getLastKnownLocation(callback: (Location?) -> Unit) = callback(null)

        override fun requestFreshLocation(callback: (Location?) -> Unit) {
            requests += 1
            pending = callback
        }

        override fun requestLocationUpdates(
            intervalMs: Long,
            minDistanceMeters: Float,
            savePower: Boolean,
            callback: (Location) -> Unit
        ) {
            updateRequests += 1
            this.intervalMs = intervalMs
            this.savePower = savePower
            updates = callback
        }

        override fun removeLocationUpdates(callback: (Location) -> Unit) {
            updateRemovals += 1
            if (updates === callback) updates = null
        }

        override fun cancel() {
            updates = null
            pending = null
        }
    }
}
