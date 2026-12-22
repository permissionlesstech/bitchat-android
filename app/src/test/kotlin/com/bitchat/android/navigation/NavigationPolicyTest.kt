package com.bitchat.android.navigation

import androidx.compose.ui.unit.LayoutDirection
import com.bitchat.android.onboarding.AppPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPolicyTest {

    @Test
    fun `rootRouteFor keeps returning users on ChatRoute while checking or initializing`() {
        assertEquals(ChatRoute, rootRouteFor(AppPhase.CHECKING, firstLaunch = false, retrying = false))
        assertEquals(ChatRoute, rootRouteFor(AppPhase.INITIALIZING, firstLaunch = false, retrying = false))
        assertEquals(ChatRoute, rootRouteFor(AppPhase.READY, firstLaunch = false, retrying = false))
    }

    @Test
    fun `rootRouteFor sends first-time, onboarding, retrying, and init-failed users to OnboardingRoute`() {
        assertEquals(OnboardingRoute, rootRouteFor(AppPhase.CHECKING, firstLaunch = true, retrying = false))
        assertEquals(OnboardingRoute, rootRouteFor(AppPhase.INITIALIZING, firstLaunch = true, retrying = false))
        assertEquals(OnboardingRoute, rootRouteFor(AppPhase.INITIALIZING, firstLaunch = false, retrying = true))
        assertEquals(OnboardingRoute, rootRouteFor(AppPhase.ONBOARDING, firstLaunch = false, retrying = false))
        assertEquals(OnboardingRoute, rootRouteFor(AppPhase.INIT_FAILED, firstLaunch = false, retrying = false))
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
