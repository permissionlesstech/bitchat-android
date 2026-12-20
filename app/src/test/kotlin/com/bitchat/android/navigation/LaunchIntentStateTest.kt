package com.bitchat.android.navigation

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LaunchIntentStateTest {

    @Test
    fun `rotation before READY preserves pending notification intent until consumed`() {
        val state = LaunchIntentState()
        val launchIntent = Intent("open_dm").putExtra("peer", "peer-a")

        state.onCreateIntent(
            intent = launchIntent,
            hasSavedInstanceState = false,
            launchedFromHistory = false,
            staleSavedScreens = false
        )
        // Simulated configuration change while still in INITIALIZING / ONBOARDING
        state.onCreateIntent(
            intent = launchIntent,
            hasSavedInstanceState = true,
            launchedFromHistory = false,
            staleSavedScreens = false
        )

        assertSame(launchIntent, state.consumePendingIntent())
        assertTrue(state.handled)

        // Subsequent rotation after READY must NOT replay the intent
        state.onCreateIntent(
            intent = launchIntent,
            hasSavedInstanceState = true,
            launchedFromHistory = false,
            staleSavedScreens = false
        )
        assertNull(state.consumePendingIntent())
    }

    @Test
    fun `warm onNewIntent while not READY queues intent for delivery when READY`() {
        val state = LaunchIntentState()
        val firstIntent = Intent("launcher")
        state.onCreateIntent(
            intent = firstIntent,
            hasSavedInstanceState = false,
            launchedFromHistory = false,
            staleSavedScreens = false
        )
        assertSame(firstIntent, state.consumePendingIntent())

        val verifyIntent = Intent(Intent.ACTION_VIEW).putExtra("verify", true)
        state.onNewIntent(verifyIntent, launchedFromHistory = false)
        assertSame(verifyIntent, state.consumePendingIntent())
        assertNull(state.consumePendingIntent())
    }

    @Test
    fun `launchedFromHistory and staleSavedScreens suppress intent replay`() {
        val historyState = LaunchIntentState()
        val notificationIntent = Intent("open_dm").apply {
            addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        historyState.onCreateIntent(
            intent = notificationIntent,
            hasSavedInstanceState = false,
            launchedFromHistory = true,
            staleSavedScreens = false
        )
        assertNull(historyState.consumePendingIntent())
        assertEquals(true, historyState.handled)

        val panicState = LaunchIntentState()
        panicState.onCreateIntent(
            intent = Intent("open_dm"),
            hasSavedInstanceState = false,
            launchedFromHistory = false,
            staleSavedScreens = true
        )
        assertNull(panicState.consumePendingIntent())
    }
}
