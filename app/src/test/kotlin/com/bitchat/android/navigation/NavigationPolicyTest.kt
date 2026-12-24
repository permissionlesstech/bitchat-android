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
