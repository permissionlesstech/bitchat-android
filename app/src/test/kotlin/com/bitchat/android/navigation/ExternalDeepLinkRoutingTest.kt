package com.bitchat.android.navigation

import com.bitchat.android.invite.GroupInviteTest
import com.bitchat.android.routeExternalDeepLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalDeepLinkRoutingTest {
    private val goldenUniversalInvite =
        "https://bitchat.free/invite#v=1&n=alice%20%26%20bob&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&b=brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA&e=qqUxc1hcLEciYiIjRXkFn4_qLPs8TIL2Oa2en6kp4LM5DlVbcSWO4cmECtRvg9AlV1lTZ8M4q81PfVSgz2BRCQ"
    private val goldenCustomInvite =
        "bitchat://invite?v=1&n=alice%20%26%20bob&k=AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA&s=5_FioQvsVZr-oZXk3OhLaVaNXSywlj60RsBoXisX8vA&p=npub10slsg2tkssm6jsh3sx80zctvvzdh5mv23hfytcteerqg8rnaz6wsvj0ehv&b=brS-4XuVdXA0yxhqXyZg__15Sj6NQPfrj8TOU2vfOHR8tBTF6StqyyOXgk-FqddZmfYMuWBf3eXYv77nmQ2IhA&e=qqUxc1hcLEciYiIjRXkFn4_qLPs8TIL2Oa2en6kp4LM5DlVbcSWO4cmECtRvg9AlV1lTZ8M4q81PfVSgz2BRCQ"

    @Test
    fun `friend and group invite links unwind to chat and open Add Friend confirmation`() {
        for ((url, scheme, host) in listOf(
            Triple(goldenUniversalInvite, "https", "bitchat.free"),
            Triple(goldenCustomInvite, "bitchat", "invite"),
            Triple("https://bitchat.free/crew#${GroupInviteTest.TRIP}", "https", "bitchat.free"),
            Triple("bitchat://crew?${GroupInviteTest.TRIP}", "bitchat", "crew")
        )) {
            val nav = AppNavigator().apply {
                initializeIfEmpty(ChatRoute)
                goTo(PrivateChatRoute("contact_1234"))
            }
            var endedPrivateChat = false
            var selectedGeohash: String? = null
            var scannedQr: String? = null

            val handled = routeExternalDeepLink(
                rawUri = url,
                scheme = scheme,
                host = host,
                navigator = nav,
                onVerifyRequest = { scannedQr = it },
                onEndPrivateChat = { endedPrivateChat = true },
                onSelectGeohash = { selectedGeohash = it }
            )

            assertTrue(handled)
            assertTrue(endedPrivateChat)
            assertNull(selectedGeohash)
            assertNull(scannedQr)
            assertEquals(
                listOf(ChatRoute, FriendInviteRoute(initialInput = url, opensAddTab = true)),
                nav.backStack.toList()
            )
        }
    }

    @Test
    fun `geohash deep link unwinds to chat, ends private chat, and selects normalized geohash`() {
        val nav = AppNavigator().apply {
            initializeIfEmpty(ChatRoute)
            goTo(MeshPeerListRoute)
            goTo(PrivateChatRoute("contact_1234"))
        }
        var endedPrivateChat = false
        var selectedGeohash: String? = null

        val handled = routeExternalDeepLink(
            rawUri = "bitchat://geohash/U4PRUY",
            scheme = "bitchat",
            host = "geohash",
            navigator = nav,
            onVerifyRequest = {},
            onEndPrivateChat = { endedPrivateChat = true },
            onSelectGeohash = { selectedGeohash = it }
        )

        assertTrue(handled)
        assertTrue(endedPrivateChat)
        assertEquals("u4pruy", selectedGeohash)
        assertEquals(listOf(ChatRoute), nav.backStack.toList())
    }

    @Test
    fun `verify deep link routes to VerificationRoute and requests confirmation`() {
        val nav = AppNavigator().apply {
            initializeIfEmpty(ChatRoute)
            goTo(ProfileRoute)
        }
        var requested: String? = null

        val handled = routeExternalDeepLink(
            rawUri = "bitchat://verify?foo=bar",
            scheme = "bitchat",
            host = "verify",
            navigator = nav,
            onVerifyRequest = { requested = it },
            onEndPrivateChat = {},
            onSelectGeohash = {}
        )

        assertTrue(handled)
        assertEquals("bitchat://verify?foo=bar", requested)
        assertEquals(listOf(ChatRoute, VerificationRoute(peerID = null)), nav.backStack.toList())
    }

    @Test
    fun `rejects forged invite links, invalid geohashes, and never pushes over StartupErrorRoute`() {
        val forgedInvite = goldenUniversalInvite.dropLast(4) + "AAAA"
        val navOnChat = AppNavigator().apply { initializeIfEmpty(ChatRoute) }

        assertFalse(
            routeExternalDeepLink(
                rawUri = forgedInvite,
                scheme = "https",
                host = "bitchat.free",
                navigator = navOnChat,
                onVerifyRequest = {},
                onEndPrivateChat = {},
                onSelectGeohash = {}
            )
        )
        assertFalse(
            routeExternalDeepLink(
                rawUri = "bitchat://geohash/invalid",
                scheme = "bitchat",
                host = "geohash",
                navigator = navOnChat,
                onVerifyRequest = {},
                onEndPrivateChat = {},
                onSelectGeohash = {}
            )
        )
        assertEquals(listOf(ChatRoute), navOnChat.backStack.toList())

        val navOnError = AppNavigator().apply { initializeIfEmpty(StartupErrorRoute) }
        assertFalse(
            routeExternalDeepLink(
                rawUri = goldenUniversalInvite,
                scheme = "https",
                host = "bitchat.free",
                navigator = navOnError,
                onVerifyRequest = {},
                onEndPrivateChat = {},
                onSelectGeohash = {}
            )
        )
        assertEquals(listOf(StartupErrorRoute), navOnError.backStack.toList())
    }
}
