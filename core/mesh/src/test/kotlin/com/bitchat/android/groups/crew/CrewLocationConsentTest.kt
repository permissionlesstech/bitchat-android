package com.bitchat.android.groups.crew

import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.geohash.LocationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Synthetic coordinates near 0°/0° only. No real location is read. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CrewLocationConsentTest {
    private val provider = FakeLocationProvider()
    private var showsPosition = false
    private var isSharing = false
    private var isSuspended = false
    private var canUseDeviceLocation = true
    private var locator: CrewPinLocator? = null

    private fun TestScope.consent(): CrewLocationConsent {
        val created = CrewPinLocator(
            ApplicationProvider.getApplicationContext(),
            providerFactory = { isAllowed -> provider.also { it.isAllowed = isAllowed } },
            elapsedRealtimeMs = { testScheduler.currentTime },
            hasPermission = { canUseDeviceLocation },
            isSystemLocationOn = { canUseDeviceLocation }
        )
        locator = created
        return CrewLocationConsent(
            locator = { locator },
            isSharing = { isSharing },
            isSuspended = { isSuspended },
            canUseDeviceLocation = { canUseDeviceLocation }
        )
    }

    private fun TestScope.fix() = Location("synthetic").apply {
        latitude = 0.0001
        longitude = -0.0002
        accuracy = 6f
        elapsedRealtimeNanos = testScheduler.currentTime * 1_000_000
    }

    @Test
    fun `without showing our position, viewing the radar reads nothing`() = runTest {
        advanceTimeBy(1_000_000)
        val consent = consent()
        val seen = mutableListOf<CrewFix?>()
        val viewing = launch { consent.ownPosition(isWanted = { showsPosition }) { locator!! }.toList(seen) }
        advanceTimeBy(10_000)

        assertFalse(consent.allowsReading)
        assertFalse(locator!!.isAllowed)
        assertEquals(0, provider.updateRequests)
        assertEquals(listOf<CrewFix?>(null), seen)
        viewing.cancel()
    }

    @Test
    fun `with it on, the radar gets our position and forgets it once closed`() = runTest {
        advanceTimeBy(1_000_000)
        showsPosition = true
        val consent = consent()
        val seen = mutableListOf<CrewFix?>()
        val viewing = launch { consent.ownPosition(isWanted = { showsPosition }) { locator!! }.toList(seen) }
        runCurrent()
        assertTrue(locator!!.isAllowed)
        assertEquals(1, provider.updateRequests)

        provider.update(fix())
        advanceTimeBy(2_001)
        assertEquals(0.0001, seen.last()!!.latitude, 0.0)

        viewing.cancel()
        runCurrent()
        assertFalse(locator!!.isAllowed)
        assertNull(locator!!.recentFix())
        assertTrue(provider.cancels > 0)
    }

    @Test
    fun `turning it off forgets the position at once`() = runTest {
        advanceTimeBy(1_000_000)
        showsPosition = true
        val consent = consent()
        val viewing = launch { consent.ownPosition(isWanted = { showsPosition }) { locator!! }.collect { } }
        runCurrent()
        provider.update(fix())
        assertTrue(locator!!.recentFix() != null)

        showsPosition = false
        consent.sync()
        assertFalse(locator!!.isAllowed)
        assertNull(locator!!.recentFix())
        // A late update is refused.
        provider.update(fix(), force = true)
        assertNull(locator!!.recentFix())
        viewing.cancel()
    }

    @Test
    fun `one radar that wants our position is enough, and only while it is shown`() = runTest {
        advanceTimeBy(1_000_000)
        val consent = consent()
        val quiet = launch { consent.ownPosition(isWanted = { false }) { locator!! }.collect { } }
        val wanting = launch { consent.ownPosition(isWanted = { true }) { locator!! }.collect { } }
        runCurrent()
        assertTrue(consent.allowsReading)

        wanting.cancel()
        runCurrent()
        assertFalse(consent.allowsReading)
        assertFalse(locator!!.isAllowed)
        quiet.cancel()
    }

    @Test
    fun `losing the permission or device location revokes reading even while it stays on`() = runTest {
        advanceTimeBy(1_000_000)
        showsPosition = true
        val consent = consent()
        val viewing = launch { consent.ownPosition(isWanted = { showsPosition }) { locator!! }.collect { } }
        runCurrent()
        provider.update(fix())
        assertTrue(locator!!.recentFix() != null)
        val requestsBefore = provider.updateRequests

        // The switch stays on, but permission or system location was turned off.
        canUseDeviceLocation = false
        consent.sync()
        assertFalse(consent.allowsReading)
        assertFalse(locator!!.isAllowed)
        assertNull(locator!!.recentFix())

        // The viewer poll does not restart updates while hardware access is missing.
        advanceTimeBy(6_000)
        assertEquals(requestsBefore, provider.updateRequests)
        assertFalse(locator!!.isAllowed)

        // Turning device location back on resumes reading automatically.
        canUseDeviceLocation = true
        advanceTimeBy(2_001)
        assertTrue(locator!!.isAllowed)
        assertEquals(requestsBefore + 1, provider.updateRequests)
        viewing.cancel()
    }

    @Test
    fun `losing device location while sharing revokes and forgets the cached fix`() = runTest {
        advanceTimeBy(1_000_000)
        isSharing = true
        val consent = consent()
        consent.sync()
        locator!!.startUpdates(10_000)
        provider.update(fix())
        assertTrue(locator!!.recentFix() != null)

        canUseDeviceLocation = false
        consent.sync()
        assertFalse(locator!!.isAllowed)
        assertNull(locator!!.recentFix())
    }

    @Test
    fun `switching the location off forgets the position for beacons`() = runTest {
        advanceTimeBy(1_000_000)
        val consent = consent()
        val location = CrewFindLocation(
            consent,
            { locator!! },
            canUseDeviceLocation = { canUseDeviceLocation },
            elapsedMs = { testScheduler.currentTime }
        )
        provider.freshLocation = fix()
        assertTrue(location.refresh(CrewFindLocation.OWN_INTERVAL_MS))
        assertTrue(location.known() != null)

        canUseDeviceLocation = false
        assertNull(location.known())

        // Switched on again, it takes a new reading.
        canUseDeviceLocation = true
        assertNull(location.known())
    }

    @Test
    fun `a share keeps reading under its own consent`() = runTest {
        advanceTimeBy(1_000_000)
        isSharing = true
        val consent = consent()
        consent.sync()
        assertTrue(locator!!.isAllowed)
        locator!!.startUpdates(10_000)
        provider.update(fix())

        consent.sync()
        assertTrue(locator!!.isAllowed)
        assertTrue(locator!!.recentFix() != null)
    }

    @Test
    fun `the radar leaves the pace to a share, and takes it back once that ends`() = runTest {
        advanceTimeBy(1_000_000)
        isSharing = true
        showsPosition = true
        val consent = consent()
        consent.sync()
        locator!!.startUpdates(CrewPinSharer.STILL_INTERVAL_MS)
        val viewing = launch { consent.ownPosition(isWanted = { showsPosition }) { locator!! }.toList() }
        advanceTimeBy(5_000)
        assertEquals(CrewPinSharer.STILL_INTERVAL_MS, provider.intervalMs)

        isSharing = false
        advanceTimeBy(5_000)
        assertEquals(CrewPinSharer.UPDATE_INTERVAL_MS, provider.intervalMs)
        viewing.cancel()
    }

    @Test
    fun `a radar that opens while a share spares the GPS turns it on`() = runTest {
        advanceTimeBy(1_000_000)
        isSharing = true
        val consent = consent()
        consent.sync()
        locator!!.startUpdates(CrewPinSharer.STILL_INTERVAL_MS, savePower = true)
        val viewing = launch { consent.ownPosition(isWanted = { showsPosition }) { locator!! }.toList() }
        advanceTimeBy(5_000)
        assertTrue(locator!!.isSavingPower)

        showsPosition = true
        advanceTimeBy(5_000)
        assertFalse(locator!!.isSavingPower)
        assertEquals(CrewPinSharer.UPDATE_INTERVAL_MS, provider.intervalMs)
        viewing.cancel()
    }

    @Test
    fun `nothing is read after a panic wipe`() = runTest {
        advanceTimeBy(1_000_000)
        isSharing = true
        showsPosition = true
        val consent = consent()
        consent.sync()
        provider.update(fix())

        isSuspended = true
        consent.sync()
        assertFalse(consent.allowsReading)
        assertFalse(locator!!.isAllowed)
        assertNull(locator!!.recentFix())
    }

    @Test
    fun `reading once allows it only until it is done`() = runTest {
        val consent = consent()
        val wasAllowed = consent.readOnce { locator!!.isAllowed }
        assertTrue(wasAllowed)
        assertFalse(locator!!.isAllowed)

        isSuspended = true
        assertFalse(consent.readOnce { locator!!.isAllowed })
    }

    private class FakeLocationProvider : LocationProvider {
        var updateRequests = 0
        var intervalMs = 0L
        var cancels = 0

        /** What a request for the location answers; none leaves it open. */
        var freshLocation: Location? = null
        var isAllowed: () -> Boolean = { false }
        private var updates: ((Location) -> Unit)? = null

        /** Delivers an update; [force] ignores consent, like a callback already in flight. */
        fun update(location: Location, force: Boolean = false) {
            if (force || isAllowed()) updates?.invoke(location)
        }

        override fun getLastKnownLocation(callback: (Location?) -> Unit) = callback(null)

        override fun requestFreshLocation(callback: (Location?) -> Unit) {
            freshLocation?.let(callback)
        }

        override fun requestLocationUpdates(
            intervalMs: Long,
            minDistanceMeters: Float,
            savePower: Boolean,
            callback: (Location) -> Unit
        ) {
            updateRequests += 1
            this.intervalMs = intervalMs
            updates = callback
        }

        override fun removeLocationUpdates(callback: (Location) -> Unit) {
            if (updates === callback) updates = null
        }

        override fun cancel() {
            cancels += 1
            updates = null
        }
    }
}
