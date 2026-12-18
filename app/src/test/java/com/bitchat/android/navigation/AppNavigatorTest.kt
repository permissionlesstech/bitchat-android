package com.bitchat.android.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigatorTest {

    @Test
    fun `goTo replaces a top SheetRoute so sheets never stack on sheets or sit beneath screens`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(ChatUserRoute(nickname = "alice", messageID = "m1"))
        assertEquals(listOf(ChatRoute, ChatUserRoute("alice", "m1")), nav.backStack.toList())

        // Opening another sheet replaces the previous sheet.
        nav.goTo(SecurityVerificationRoute("peer-1"))
        assertEquals(listOf(ChatRoute, SecurityVerificationRoute("peer-1")), nav.backStack.toList())

        // Opening a full screen while a sheet is open removes the sheet first.
        nav.goTo(PrivateChatRoute("peer-1"))
        assertEquals(listOf(ChatRoute, PrivateChatRoute("peer-1")), nav.backStack.toList())
    }

    @Test
    fun `goTo ignores duplicate equal route on top`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(MeshPeerListRoute)
        nav.goTo(MeshPeerListRoute)
        assertEquals(listOf(ChatRoute, MeshPeerListRoute), nav.backStack.toList())
    }

    @Test
    fun `popTo returns false and leaves stack untouched when target is absent`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(OnboardingRoute)

        assertFalse(nav.popTo(ChatRoute))
        assertEquals(listOf(OnboardingRoute), nav.backStack.toList())
    }

    @Test
    fun `popTo unwinds cleanly to ChatRoute when present`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(MeshPeerListRoute)
        nav.goTo(PrivateChatRoute("peer-a"))

        assertTrue(nav.popTo(ChatRoute))
        assertEquals(listOf(ChatRoute), nav.backStack.toList())
    }

    @Test
    fun `goBack pops non-root entries and returns false at root`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(AboutRoute)

        assertTrue(nav.goBack())
        assertEquals(listOf(ChatRoute), nav.backStack.toList())
        assertFalse(nav.goBack())
    }

    @Test
    fun `snapshot and restore round-trips all polymorphic NavKey routes`() {
        val original = AppNavigator()
        original.initializeIfEmpty(ChatRoute)
        original.goTo(MeshPeerListRoute)
        original.goTo(PrivateChatRoute("group-123"))
        original.goTo(AboutRoute)
        original.goTo(DebugSettingsRoute)
        original.goTo(LocationChannelsRoute)
        original.goTo(LocationNotesRoute)
        original.goTo(VerificationRoute(peerID = "peer-42"))
        original.goTo(SecurityVerificationRoute(conversationID = "conv-99"))

        val saved = original.snapshot()
        val restored = AppNavigator()
        assertTrue(restored.restore(saved))
        assertEquals(original.backStack.toList(), restored.backStack.toList())
    }

    @Test
    fun `every sealed AppRoute subtype round-trips through AppRouteCodec`() {
        val sampleRoutes: List<AppRoute> = listOf(
            OnboardingRoute,
            ChatRoute,
            MeshPeerListRoute,
            PrivateChatRoute("conv-1"),
            AboutRoute,
            DebugSettingsRoute,
            LocationChannelsRoute,
            LocationNotesRoute,
            VerificationRoute(null),
            VerificationRoute("peer-1"),
            ChatUserRoute("alice", null),
            ChatUserRoute("alice", "msg-1"),
            SecurityVerificationRoute("conv-1")
        )
        val coveredClasses = sampleRoutes.map { it::class }.toSet()
        val declaredClasses = AppRoute::class.sealedSubclasses.toSet()
        assertEquals("Every AppRoute subtype must be covered by codec tests", declaredClasses, coveredClasses)

        sampleRoutes.forEach { route ->
            val encoded = AppRouteCodec.encode(route)
            assertEquals(route, encoded?.let(AppRouteCodec::decode))
        }
    }
}
