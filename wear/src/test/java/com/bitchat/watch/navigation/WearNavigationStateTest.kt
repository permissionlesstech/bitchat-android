package com.bitchat.watch.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WearNavigationStateTest {

    @Test
    fun `notification dm goes back to main chat`() {
        val navigation = WearNavigationState()
        navigation.navigate(WearScreen.People)
        navigation.navigate(WearScreen.Nickname)

        navigation.openDmFromNotification("peer-a")

        assertEquals(WearScreen.Dm("peer-a"), navigation.screen)
        assertTrue(navigation.goBack())
        assertEquals(WearScreen.Chat, navigation.screen)
        assertFalse(navigation.canGoBack)
    }

    @Test
    fun `dm opened from people also goes back to main chat`() {
        val navigation = WearNavigationState()
        navigation.navigate(WearScreen.People)
        navigation.navigate(WearScreen.Dm("peer-a"))

        assertTrue(navigation.goBack())

        assertEquals(WearScreen.Chat, navigation.screen)
        assertFalse(navigation.canGoBack)
    }

    @Test
    fun `dm text input returns to dm before main chat`() {
        val navigation = WearNavigationState()
        navigation.navigate(WearScreen.People)
        navigation.navigate(WearScreen.Dm("peer-a"))
        navigation.navigate(WearScreen.TextInput("peer-a"))

        assertTrue(navigation.goBack())
        assertEquals(WearScreen.Dm("peer-a"), navigation.screen)

        assertTrue(navigation.goBack())
        assertEquals(WearScreen.Chat, navigation.screen)
        assertFalse(navigation.canGoBack)
    }

    @Test
    fun `normal app launch resets an open dm to main chat`() {
        val navigation = WearNavigationState()
        navigation.openDmFromNotification("peer-a")

        navigation.openChat()

        assertEquals(WearScreen.Chat, navigation.screen)
        assertFalse(navigation.canGoBack)
    }

    @Test
    fun `user detail and verification return through dm before main chat`() {
        val navigation = WearNavigationState()
        navigation.openDmFromNotification("peer-a")
        navigation.navigate(WearScreen.UserDetail("peer-a"))
        navigation.navigate(WearScreen.Verification("peer-a"))

        assertTrue(navigation.goBack())
        assertEquals(WearScreen.UserDetail("peer-a"), navigation.screen)

        assertTrue(navigation.goBack())
        assertEquals(WearScreen.Dm("peer-a"), navigation.screen)

        assertTrue(navigation.goBack())
        assertEquals(WearScreen.Chat, navigation.screen)
    }

    @Test
    fun `dm walkie-talkie returns through details and dm and survives recreation`() {
        val navigation = WearNavigationState()
        navigation.openDmFromNotification("peer-a")
        navigation.navigate(WearScreen.UserDetail("peer-a"))
        navigation.navigate(WearScreen.Walkie("peer-a"))
        assertEquals(WearScreen.UserDetail("peer-a"), navigation.previousScreen)

        val restored = requireNotNull(WearNavigationState.restore(navigation.toSavedStateValues()))
        assertEquals(WearScreen.Walkie("peer-a"), restored.screen)
        assertTrue(restored.goBack())
        assertEquals(WearScreen.UserDetail("peer-a"), restored.screen)
        assertTrue(restored.goBack())
        assertEquals(WearScreen.Dm("peer-a"), restored.screen)
        assertTrue(
            WearNavigationState.keyOf(WearScreen.Walkie("peer-a")) !=
                WearNavigationState.keyOf(WearScreen.Dm("peer-a"))
        )
    }

    @Test
    fun `a check-in opens the crew radar, which goes back to its group and survives recreation`() {
        val navigation = WearNavigationState()
        navigation.navigate(WearScreen.People)
        navigation.openCrewRadarFromNotification("group_a")
        assertEquals(WearScreen.CrewRadar("group_a"), navigation.screen)

        val restored = requireNotNull(WearNavigationState.restore(navigation.toSavedStateValues()))
        assertEquals(WearScreen.CrewRadar("group_a"), restored.screen)
        assertTrue(restored.goBack())
        assertEquals(WearScreen.Dm("group_a"), restored.screen)
        assertTrue(restored.goBack())
        assertEquals(WearScreen.Chat, restored.screen)
    }

    @Test
    fun `navigation state survives activity recreation`() {
        val navigation = WearNavigationState()
        navigation.openDmFromNotification("peer-a")
        navigation.navigate(WearScreen.UserDetail("peer-a"))
        navigation.navigate(WearScreen.Verification("peer-a"))

        val restored = WearNavigationState.restore(navigation.toSavedStateValues())

        requireNotNull(restored)
        assertEquals(WearScreen.Verification("peer-a"), restored.screen)
        assertTrue(restored.goBack())
        assertEquals(WearScreen.UserDetail("peer-a"), restored.screen)
        assertTrue(restored.goBack())
        assertEquals(WearScreen.Dm("peer-a"), restored.screen)
        assertTrue(restored.goBack())
        assertEquals(WearScreen.Chat, restored.screen)
    }

    @Test
    fun `unhandled notification launch survives activity recreation`() {
        val request = WearLaunchRequest(
            id = 42L,
            target = WearLaunchTarget.Dm("peer-a")
        )

        val restored = restoreWearLaunchRequest(request.toSavedStateValues())

        assertEquals(request, restored)
    }

    @Test
    fun `swipe reveals the screen that back lands on`() {
        val navigation = WearNavigationState()
        assertEquals(null, navigation.previousScreen)

        navigation.navigate(WearScreen.People)
        assertEquals(WearScreen.Chat, navigation.previousScreen)

        navigation.navigate(WearScreen.Dm("peer-a"))
        // A DM always goes back to the main chat, so that is what a swipe must reveal.
        assertEquals(WearScreen.Chat, navigation.previousScreen)

        navigation.navigate(WearScreen.UserDetail("peer-a"))
        assertEquals(WearScreen.Dm("peer-a"), navigation.previousScreen)
        navigation.goBack()
        assertEquals(WearScreen.Dm("peer-a"), navigation.screen)
    }

    @Test
    fun `screen keys are distinct per peer and stable`() {
        assertEquals(
            WearNavigationState.keyOf(WearScreen.Dm("peer-a")),
            WearNavigationState.keyOf(WearScreen.Dm("peer-a"))
        )
        assertTrue(
            WearNavigationState.keyOf(WearScreen.Dm("peer-a")) !=
                WearNavigationState.keyOf(WearScreen.UserDetail("peer-a"))
        )
        assertTrue(
            WearNavigationState.keyOf(WearScreen.TextInput(null)) !=
                WearNavigationState.keyOf(WearScreen.TextInput("peer-a"))
        )
    }
}
