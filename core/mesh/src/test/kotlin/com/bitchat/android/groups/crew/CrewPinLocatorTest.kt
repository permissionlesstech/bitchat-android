package com.bitchat.android.groups.crew

import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Synthetic coordinates near 0°/0° only. No real location is read. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CrewPinLocatorTest {
    private val provider = FakeLocationProvider()
    private var hasPermission = true
    private var isSystemLocationOn = true

    private fun TestScope.locator() = CrewPinLocator(
        ApplicationProvider.getApplicationContext(),
        providerFactory = { isAllowed -> provider.also { it.isAllowed = isAllowed } },
        elapsedRealtimeMs = { testScheduler.currentTime },
        hasPermission = { hasPermission },
        isSystemLocationOn = { isSystemLocationOn }
    )

    private fun TestScope.fixTakenAgo(ageMs: Long) = Location("synthetic").apply {
        latitude = 0.0001
        longitude = -0.0002
        accuracy = 6f
        elapsedRealtimeNanos = (testScheduler.currentTime - ageMs) * 1_000_000
    }

    @Test
    fun `nothing is read until some group shares`() = runTest {
        val locator = locator()
        assertSame(CrewFixResult.Unavailable, locator.freshFix())
        assertEquals(0, provider.requests)
    }

    @Test
    fun `crew consent, not the location channels setting, decides what the provider answers`() = runTest {
        assertFalse(LiveLocationPrivacyGate.isEnabled)
        val locator = locator()
        assertFalse(provider.isAllowed())
        locator.setAllowed(true)
        assertTrue(provider.isAllowed())

        advanceTimeBy(1_000_000)
        val result = async { locator.freshFix() }
        runCurrent()
        provider.answer(fixTakenAgo(0))
        assertTrue(result.await() is CrewFixResult.Found)
    }

    @Test
    fun `nothing is read without the location permission`() = runTest {
        val locator = locator().apply { setAllowed(true) }
        hasPermission = false
        assertSame(CrewFixResult.Unavailable, locator.freshFix())
        assertEquals(0, provider.requests)
    }

    @Test
    fun `a fresh fix is found and kept for check-ins until revoked`() = runTest {
        advanceTimeBy(1_000_000)
        val locator = locator().apply { setAllowed(true) }
        val result = async { locator.freshFix() }
        runCurrent()
        provider.answer(fixTakenAgo(1_000))

        val fix = (result.await() as CrewFixResult.Found).fix
        assertEquals(0.0001, fix.latitude, 0.0)
        assertSame(fix, locator.recentFix())

        locator.setAllowed(false)
        assertNull(locator.recentFix())
        assertTrue(provider.cancels > 0)
    }

    @Test
    fun `a fix older than two minutes does not count`() = runTest {
        advanceTimeBy(1_000_000)
        val locator = locator().apply { setAllowed(true) }
        val result = async { locator.freshFix() }
        runCurrent()
        provider.answer(fixTakenAgo(CrewPinLocator.MAX_FIX_AGE_MS + 1))

        assertSame(CrewFixResult.TimedOut, result.await())
        assertNull(locator.recentFix())
    }

    @Test
    fun `a kept fix ages out`() = runTest {
        advanceTimeBy(1_000_000)
        val locator = locator().apply { setAllowed(true) }
        val result = async { locator.freshFix() }
        runCurrent()
        provider.answer(fixTakenAgo(0))
        result.await()

        advanceTimeBy(CrewPinLocator.MAX_FIX_AGE_MS + 1)
        assertNull(locator.recentFix())
    }

    @Test
    fun `no answer within the timeout gives up and cancels the request`() = runTest {
        val locator = locator().apply { setAllowed(true) }
        val result = async { locator.freshFix() }
        advanceTimeBy(CrewPinLocator.FIX_TIMEOUT_MS + 1)

        assertSame(CrewFixResult.TimedOut, result.await())
        assertEquals(1, provider.cancels)
    }

    @Test
    fun `updates ask again after a timed-out fix cancelled them`() = runTest {
        val locator = locator().apply { setAllowed(true) }
        locator.startUpdates(10_000)
        assertEquals(1, provider.updateRequests)
        val result = async { locator.freshFix() }
        advanceTimeBy(CrewPinLocator.FIX_TIMEOUT_MS + 1)
        result.await()

        locator.startUpdates(10_000)
        assertEquals(2, provider.updateRequests)
    }

    @Test
    fun `another pace replaces the running updates`() = runTest {
        val locator = locator().apply { setAllowed(true) }
        locator.startUpdates(30_000)
        locator.startUpdates(30_000)
        assertEquals(1, provider.updateRequests)
        locator.startUpdates(60_000)
        assertEquals(2, provider.updateRequests)
        assertTrue(locator.isUpdating)

        provider.update(fixTakenAgo(0))
        assertTrue(locator.recentFix() != null)
    }

    @Test
    fun `rough updates confirm the last fix but never replace it`() = runTest {
        advanceTimeBy(1_000_000)
        val locator = locator().apply { setAllowed(true) }
        locator.startUpdates(60_000)
        provider.update(fixTakenAgo(0))
        locator.startUpdates(60_000, savePower = true)
        assertEquals(2, provider.updateRequests)
        assertTrue(locator.isSavingPower)

        advanceTimeBy(60_000)
        provider.update(fixTakenAgo(0).apply { accuracy = CrewPinLocator.MAX_ROUGH_ACCURACY_METERS + 1 })
        assertNull(locator.roughFix)
        provider.update(fixTakenAgo(0).apply { latitude = 0.0003; accuracy = 60f })
        assertNull(locator.recentFix(maxAgeMs = 30_000))

        locator.confirmPlace(locator.roughFix!!)
        val confirmed = locator.recentFix(maxAgeMs = 0)!!
        assertEquals(0.0001, confirmed.latitude, 0.0)
        assertEquals(6f, confirmed.accuracyMeters)

        locator.setAllowed(false)
        assertNull(locator.roughFix)
    }

    @Test
    fun `a fix that arrives after sharing stopped is refused and not kept`() = runTest {
        advanceTimeBy(1_000_000)
        val locator = locator().apply { setAllowed(true) }
        val result = async { locator.freshFix() }
        runCurrent()
        locator.setAllowed(false)
        provider.answer(fixTakenAgo(0))

        assertSame(CrewFixResult.Unavailable, result.await())
        locator.setAllowed(true)
        assertNull(locator.recentFix())
    }

    @Test
    fun `updates keep the latest fix and stop when consent is revoked`() = runTest {
        advanceTimeBy(1_000_000)
        val locator = locator()
        locator.startUpdates(10_000)
        assertEquals(0, provider.updateRequests)

        locator.setAllowed(true)
        locator.startUpdates(10_000)
        locator.startUpdates(10_000)
        assertEquals(1, provider.updateRequests)
        provider.update(fixTakenAgo(0))
        assertEquals(0.0001, locator.recentFix()!!.latitude, 0.0)

        locator.setAllowed(false)
        assertNull(locator.recentFix())
        // A late update after revoking is not kept.
        provider.update(fixTakenAgo(0), force = true)
        locator.setAllowed(true)
        assertNull(locator.recentFix())
    }

    @Test
    fun `revoking permission or system location hides and forgets the cached fix at once`() = runTest {
        advanceTimeBy(1_000_000)
        val locator = locator().apply { setAllowed(true) }
        locator.startUpdates(10_000)
        provider.update(fixTakenAgo(0))
        assertTrue(locator.recentFix() != null)

        hasPermission = false
        assertNull(locator.recentFix())
        // Re-granting permission does not resurrect the forgotten fix.
        hasPermission = true
        assertNull(locator.recentFix())

        provider.update(fixTakenAgo(0))
        assertTrue(locator.recentFix() != null)
        isSystemLocationOn = false
        assertNull(locator.recentFix())
        provider.update(fixTakenAgo(0))
        isSystemLocationOn = true
        assertNull(locator.recentFix())
    }

    private class FakeLocationProvider : LocationProvider {
        var requests = 0
        var cancels = 0
        /** The consent the locator handed over. */
        var isAllowed: () -> Boolean = { false }
        private var pending: ((Location?) -> Unit)? = null

        /** Like the real providers, answers nothing while consent is missing. */
        fun answer(location: Location?) {
            pending?.invoke(location?.takeIf { isAllowed() })
            pending = null
        }

        override fun getLastKnownLocation(callback: (Location?) -> Unit) = callback(null)

        override fun requestFreshLocation(callback: (Location?) -> Unit) {
            requests += 1
            pending = callback
        }

        var updateRequests = 0
        private var updates: ((Location) -> Unit)? = null

        /** Delivers an update; [force] ignores consent, like a callback already in flight. */
        fun update(location: Location, force: Boolean = false) {
            if (force || isAllowed()) updates?.invoke(location)
        }

        override fun requestLocationUpdates(
            intervalMs: Long,
            minDistanceMeters: Float,
            savePower: Boolean,
            callback: (Location) -> Unit
        ) {
            updateRequests += 1
            updates = callback
        }

        override fun removeLocationUpdates(callback: (Location) -> Unit) {
            if (updates === callback) updates = null
        }

        override fun cancel() {
            cancels += 1
        }
    }
}
