package com.bitchat.android.panic

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartupWipeTest {

    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        StartupWipe.resetForTest()
        PanicMarker.clearPending(context)
        PanicMarker.takeSavedScreensStale(context)
        PanicOutcome.consume(context)
    }

    @After
    fun tearDown() {
        StartupWipe.resetForTest()
        PanicMarker.clearPending(context)
        PanicMarker.takeSavedScreensStale(context)
        PanicOutcome.consume(context)
    }

    @Test
    fun `no pending marker is a clean no-op`() {
        val result = StartupWipe.finishPendingWipe(context)
        assertFalse(result.foundPending)
        assertTrue(result.markerClear)
        assertFalse(StartupWipe.isIncompleteOnLaunch)
        assertNull(PanicOutcome.consume(context))
    }

    @Test
    fun `pending marker finishes wipe, clears marker, marks stale screens, and records COMPLETE`() {
        assertTrue(PanicMarker.markPending(context))

        val result = StartupWipe.finishPendingWipe(context) {
            WipeResult(confirmed = true)
        }

        assertTrue(result.foundPending)
        assertTrue(result.markerClear)
        assertFalse(PanicMarker.isPending(context))
        assertFalse(StartupWipe.isIncompleteOnLaunch)
        assertTrue(StartupWipe.takeStaleSavedScreens(context))
        assertFalse(StartupWipe.takeStaleSavedScreens(context))
        assertEquals(PanicOutcome.COMPLETE, PanicOutcome.consume(context))
        assertNull(PanicOutcome.consume(context))
    }

    @Test
    fun `unconfirmed pending wipe does NOT throw crash-loop exception and enters fail-closed recovery`() {
        assertTrue(PanicMarker.markPending(context))

        val result = StartupWipe.finishPendingWipe(context) {
            WipeResult(confirmed = false, leftoverPaths = listOf("databases/bitchat_conversations.db"))
        }

        assertTrue(result.foundPending)
        assertFalse(result.markerClear)
        assertTrue("Pending marker must remain so retry can finish it", PanicMarker.isPending(context))
        assertTrue("App must enter fail-closed recovery mode instead of crashing", StartupWipe.isIncompleteOnLaunch)
        assertEquals(PanicOutcome.INCOMPLETE, PanicOutcome.consume(context))
    }
}
