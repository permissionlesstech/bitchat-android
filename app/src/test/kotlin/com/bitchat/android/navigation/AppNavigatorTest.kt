package com.bitchat.android.navigation

import kotlin.reflect.KClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigatorTest {

    @Test
    fun `goTo replaces a top SheetRoute so sheets never stack on sheets or sit beneath screens`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(WalkieTalkieRoute(peerID = "peer-1"))
        assertEquals(listOf(ChatRoute, WalkieTalkieRoute(peerID = "peer-1")), nav.backStack.toList())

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
    fun `what finishes after its page was left does not replace another page`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(PrivateChatRoute("peer-1"))
        nav.goTo(MiniAppsRoute("peer-1"))
        nav.goBack()
        nav.replaceIfTop(MiniAppsRoute("peer-1"), MiniAppRoute("peer-1", "invite"))
        assertEquals(listOf(ChatRoute, PrivateChatRoute("peer-1")), nav.backStack.toList())
        nav.goTo(MiniAppsRoute("peer-1"))
        nav.replaceIfTop(MiniAppsRoute("peer-1"), MiniAppRoute("peer-1", "invite"))
        assertEquals(MiniAppRoute("peer-1", "invite"), nav.backStack.last())
    }

    @Test
    fun `popTo returns false and leaves stack untouched when target is absent`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(StartupErrorRoute)

        assertFalse(nav.popTo(ChatRoute))
        assertEquals(listOf(StartupErrorRoute), nav.backStack.toList())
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
    fun `remove dismisses MeshPeerListRoute without popping a newly opened PrivateChatRoute`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(MeshPeerListRoute)

        // Simulates clicking a peer/conversation/group in MeshPeerListSheet:
        // showPrivateChatSheet pushes PrivateChatRoute, then onDismiss removes MeshPeerListRoute.
        nav.goTo(PrivateChatRoute("peer-1"))
        assertTrue(nav.remove(MeshPeerListRoute))

        assertEquals(listOf(ChatRoute, PrivateChatRoute("peer-1")), nav.backStack.toList())
    }

    @Test
    fun `remove is idempotent when SheetRoute was already stripped by goTo`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        val sheetRoute = WalkieTalkieRoute(peerID = "peer-1")
        nav.goTo(sheetRoute)

        // Simulates tapping Send Private Message in a sheet:
        // goTo(PrivateChatRoute) strips SheetRoute, then onDismiss removes sheetRoute (no-op).
        nav.goTo(PrivateChatRoute("peer-1"))
        assertFalse(nav.remove(sheetRoute))

        assertEquals(listOf(ChatRoute, PrivateChatRoute("peer-1")), nav.backStack.toList())
    }

    @Test
    fun `remove never removes the root route and does not double-pop after removeMatching`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(MeshPeerListRoute)
        val chat = PrivateChatRoute("peer-1")
        nav.goTo(chat)

        // Closing the private chat via onClosePrivateChat followed by route-specific onDismiss
        // must leave MeshPeerListRoute intact rather than double-popping.
        assertTrue(nav.removeMatching { it == chat })
        assertFalse(nav.remove(chat))
        assertEquals(listOf(ChatRoute, MeshPeerListRoute), nav.backStack.toList())

        // Root route is always protected.
        assertFalse(nav.remove(ChatRoute))
        assertEquals(listOf(ChatRoute, MeshPeerListRoute), nav.backStack.toList())
    }

    @Test
    fun `removeMatching clears PrivateChatRoute and overlaid SecurityVerificationRoute together`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(MeshPeerListRoute)
        nav.goTo(PrivateChatRoute("group-1"))
        nav.goTo(SecurityVerificationRoute("group-1"))

        assertTrue(
            nav.removeMatching { route ->
                when (route) {
                    is PrivateChatRoute -> route.conversationID == "group-1"
                    is SecurityVerificationRoute -> route.conversationID == "group-1"
                    else -> false
                }
            }
        )
        assertEquals(listOf(ChatRoute, MeshPeerListRoute), nav.backStack.toList())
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
        original.goTo(PlaceFeedRoute)
        original.goTo(NoticesRoute)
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
            StartupErrorRoute,
            WelcomeRoute,
            ChatRoute,
            MeshPeerListRoute,
            PeopleRoute,
            PrivateChatRoute("conv-1"),
            ConversationInfoRoute("conv-1"),
            SharedMediaRoute("conv-1"),
            MiniAppsRoute("conv-1"),
            MiniAppRoute("conv-1", "[bitchat-app:v1:AA-_]"),
            MiniAppRoute("conv-1", "[bitchat-app:v1:AA-_]", host = "peer-1"),
            AboutRoute,
            DebugSettingsRoute,
            LocationChannelsRoute,
            PlaceFeedRoute,
            NoticesRoute,
            VerificationRoute(null),
            VerificationRoute("peer-1"),
            VerificationRoute(scans = true),
            VerificationRoute("peer-1", scans = true),
            FriendInviteRoute(),
            FriendInviteRoute(
                initialInput = "https://bitchat.free/invite#v=1&n=alice",
                opensAddTab = true
            ),
            ProfileRoute,
            SecurityVerificationRoute("conv-1"),
            WalkieTalkieRoute(),
            WalkieTalkieRoute(peerID = "peer-1", meshPeerID = "mesh-1", displayName = "alice")
        )
        val coveredClasses = sampleRoutes.map { it::class }.toSet()
        val declaredClasses = leafClasses(AppRoute::class)
        assertEquals("Every AppRoute subtype must be covered by codec tests", declaredClasses, coveredClasses)

        sampleRoutes.forEach { route ->
            val encoded = AppRouteCodec.encode(route)
            assertEquals(route, encoded?.let(AppRouteCodec::decode))
        }
    }

    private fun leafClasses(type: KClass<out AppRoute>): Set<KClass<out AppRoute>> =
        if (type.isSealed) type.sealedSubclasses.flatMap(::leafClasses).toSet() else setOf(type)

    @Test
    fun `a chat stays open while its overview is in front, and ends with the last of the two`() {
        val chat = PrivateChatRoute("peer-a")
        val info = ConversationInfoRoute("peer-a")
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(chat)
        nav.goTo(info)
        assertTrue(nav.staysInConversation(left = chat))

        // Verification opens as a sheet over the overview.
        nav.goTo(SecurityVerificationRoute("peer-a"))
        assertTrue(nav.staysInConversation(left = chat))

        nav.goBack()
        nav.goBack()
        assertTrue(nav.staysInConversation(left = info))

        nav.goBack()
        assertFalse(nav.staysInConversation(left = chat))
    }

    @Test
    fun `a chat stays open under another one until it leaves the stack`() {
        val chat = PrivateChatRoute("peer-a")
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(chat)
        // The activity is destroyed with the page still on the stack.
        assertFalse(nav.staysInConversation(left = chat))

        // A group, one of its members, and the chat with them.
        val member = ConversationInfoRoute("peer-b")
        nav.goTo(member)
        assertTrue(nav.staysInConversation(left = chat))
        nav.goTo(PrivateChatRoute("peer-b"))
        assertTrue(nav.staysInConversation(left = member))

        nav.popTo(chat)
        assertFalse(nav.staysInConversation(left = PrivateChatRoute("peer-b")))
        nav.popTo(ChatRoute)
        nav.goTo(member)
        assertFalse(nav.staysInConversation(left = chat))
    }

    @Test
    fun `a profile alone does not count as an open chat`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(ConversationInfoRoute("peer-a"))
        assertFalse(nav.isChatOpen("peer-a"))

        nav.goTo(PrivateChatRoute("peer-a"))
        assertTrue(nav.isChatOpen("peer-a"))
        nav.goTo(SharedMediaRoute("peer-a"))
        assertTrue(nav.isChatOpen("peer-a"))
    }

    @Test
    fun `switchRoot preserves ChatRoute back stack across temporary StartupErrorRoute detour`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(MeshPeerListRoute)
        nav.goTo(PrivateChatRoute("peer-a"))

        // Startup fails -> root switches to StartupErrorRoute.
        nav.switchRoot(StartupErrorRoute)
        assertEquals(listOf(StartupErrorRoute), nav.backStack.toList())

        // Retry succeeds -> root returns to ChatRoute and restores the open chat stack.
        nav.switchRoot(ChatRoute)
        assertEquals(
            listOf(ChatRoute, MeshPeerListRoute, PrivateChatRoute("peer-a")),
            nav.backStack.toList()
        )
    }

    @Test
    fun `switchRoot strips transient SheetRoute overlays when suspending ChatRoute stack`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(PrivateChatRoute("peer-a"))
        nav.goTo(SecurityVerificationRoute("peer-a"))

        nav.switchRoot(StartupErrorRoute)
        assertEquals(listOf(StartupErrorRoute), nav.backStack.toList())

        nav.switchRoot(ChatRoute)
        assertEquals(listOf(ChatRoute, PrivateChatRoute("peer-a")), nav.backStack.toList())
    }

    @Test
    fun `explicit reset clears any suspended ChatRoute stack`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(PrivateChatRoute("peer-a"))

        nav.switchRoot(StartupErrorRoute)
        nav.reset(StartupErrorRoute)
        nav.switchRoot(ChatRoute)

        assertEquals(listOf(ChatRoute), nav.backStack.toList())
    }

    @Test
    fun `goTo moves an existing non-adjacent route to top instead of creating duplicate NavKeys`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(PrivateChatRoute("alice"))
        nav.goTo(PrivateChatRoute("bob"))
        nav.goTo(PrivateChatRoute("alice"))

        assertEquals(
            listOf(ChatRoute, PrivateChatRoute("bob"), PrivateChatRoute("alice")),
            nav.backStack.toList()
        )
    }

    @Test
    fun `removeMatching also prunes routes suspended across a StartupErrorRoute detour`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        nav.goTo(MeshPeerListRoute)
        nav.goTo(PrivateChatRoute("group-1"))

        nav.switchRoot(StartupErrorRoute)
        assertTrue(nav.removeMatching { it is PrivateChatRoute && it.conversationID == "group-1" })

        nav.switchRoot(ChatRoute)
        assertEquals(listOf(ChatRoute, MeshPeerListRoute), nav.backStack.toList())
    }

    @Test
    fun `going somewhere is reported but a screen removing itself is not`() {
        val nav = AppNavigator()
        nav.initializeIfEmpty(ChatRoute)
        var reports = 0
        nav.onUserNavigation = { reports++ }

        nav.goTo(MeshPeerListRoute)
        assertEquals(1, reports)
        nav.remove(MeshPeerListRoute)
        assertEquals(1, reports)
        nav.goTo(MeshPeerListRoute)
        nav.goBack()
        assertEquals(3, reports)
        nav.popTo(ChatRoute)
        assertEquals(4, reports)
        nav.switchRoot(ChatRoute)
        assertEquals("no switch", 4, reports)
        nav.switchRoot(StartupErrorRoute)
        assertEquals(5, reports)
    }
}
