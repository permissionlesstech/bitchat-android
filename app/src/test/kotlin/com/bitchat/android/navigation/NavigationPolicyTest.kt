package com.bitchat.android.navigation

import androidx.compose.ui.unit.LayoutDirection
import com.bitchat.android.onboarding.AppPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPolicyTest {

    @Test
    fun `everyone starts in chat and only a failed start leaves it`() {
        assertEquals(ChatRoute, rootRouteFor(AppPhase.STARTING))
        assertEquals(ChatRoute, rootRouteFor(AppPhase.READY))
        assertEquals(StartupErrorRoute, rootRouteFor(AppPhase.INIT_FAILED))
    }

    @Test
    fun `a fresh install sees the welcome first, unless the app failed to start`() {
        assertEquals(WelcomeRoute, rootRouteFor(AppPhase.STARTING, welcomeDue = true))
        assertEquals(WelcomeRoute, rootRouteFor(AppPhase.READY, welcomeDue = true))
        assertEquals(StartupErrorRoute, rootRouteFor(AppPhase.INIT_FAILED, welcomeDue = true))
    }

    @Test
    fun `intents wait for startup and for the welcome`() {
        assertTrue(LaunchIntentPolicy.canDeliver(AppPhase.READY, welcomeDue = false))
        assertFalse(LaunchIntentPolicy.canDeliver(AppPhase.READY, welcomeDue = true))
        assertFalse(LaunchIntentPolicy.canDeliver(AppPhase.STARTING, welcomeDue = false))
        assertFalse(LaunchIntentPolicy.canDeliver(AppPhase.INIT_FAILED, welcomeDue = false))
    }

    @Test
    fun `launchIntentAlreadyHandled blocks replay after rotation, prior handling, or Recents relaunch`() {
        assertFalse(LaunchIntentPolicy.launchIntentAlreadyHandled(false, false))
        assertTrue(LaunchIntentPolicy.launchIntentAlreadyHandled(true, false))
        assertTrue(LaunchIntentPolicy.launchIntentAlreadyHandled(false, true))
        assertTrue(LaunchIntentPolicy.launchIntentAlreadyHandled(true, true))
        assertTrue(
            LaunchIntentPolicy.launchIntentAlreadyHandled(
                hasSavedInstanceState = false,
                alreadyHandledInRetainedSession = false,
                launchedFromHistory = true
            )
        )
    }

    @Test
    fun `ScreenTransitions mirrors horizontal slide direction in RTL`() {
        assertEquals(1, ScreenTransitions.directionSign(LayoutDirection.Ltr))
        assertEquals(-1, ScreenTransitions.directionSign(LayoutDirection.Rtl))
    }
}
