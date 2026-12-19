package com.bitchat.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the intent an Activity is created with is acted on, and when it is only an old one handed back. */
class LaunchIntentPolicyTest {

    @Test
    fun `a fresh start acts on its intent`() {
        // A notification tap, a verify link or the launcher, with no Activity to restore.
        assertFalse(handled(hasSavedState = false))
    }

    @Test
    fun `a fresh start after a panic still acts on its intent`() {
        // Panic, Back, then a notification for the new identity: nothing is restored, so nothing
        // is discarded, and the tap opens its chat although the mark is still set.
        assertFalse(handled(hasSavedState = false, savedScreensStale = true))
    }

    @Test
    fun `a restore keeps what the earlier Activity said`() {
        assertTrue(handled(hasSavedState = true, savedHandled = true))
        // Stopped behind onboarding before init finished: still owed.
        assertFalse(handled(hasSavedState = true, savedHandled = false))
    }

    @Test
    fun `a restore from Recents keeps what the earlier Activity said`() {
        assertTrue(handled(hasSavedState = true, savedHandled = true, launchedFromHistory = true))
        assertFalse(handled(hasSavedState = true, savedHandled = false, launchedFromHistory = true))
    }

    @Test
    fun `an intent handed back with state saved before a panic is never acted on`() {
        // Opened from a notification, panic, process killed, back through Recents or the launcher.
        for (savedHandled in listOf(true, false)) {
            for (fromHistory in listOf(true, false)) {
                assertTrue(
                    "savedHandled=$savedHandled fromHistory=$fromHistory",
                    handled(
                        hasSavedState = true,
                        savedScreensStale = true,
                        savedHandled = savedHandled,
                        launchedFromHistory = fromHistory,
                    ),
                )
            }
        }
    }

    @Test
    fun `a finished Activity relaunched from Recents does not act on its old intent`() {
        // Opened from a notification, panic, Back, then Recents: no state, the same intent.
        assertTrue(handled(hasSavedState = false, launchedFromHistory = true))
        assertTrue(handled(hasSavedState = false, savedScreensStale = true, launchedFromHistory = true))
    }

    private fun handled(
        hasSavedState: Boolean,
        savedScreensStale: Boolean = false,
        savedHandled: Boolean = false,
        launchedFromHistory: Boolean = false,
    ) = launchIntentAlreadyHandled(hasSavedState, savedScreensStale, savedHandled, launchedFromHistory)
}
