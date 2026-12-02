package com.bitchat.android.nostr

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicLong

/**
 * A relay socket belongs to the network route it was created on. Once the route has changed (Tor
 * switched on or off), such a socket is never kept, never counted as open and never listened to,
 * and its relay connects again on the new route.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NostrRelayStaleRouteSocketTest {
    private val dispatcher = StandardTestDispatcher()
    private val sockets = RecordingSocketClient()
    private val routeGeneration = AtomicLong(0)
    private val manager = newRelayManager(
        clients = object : NostrHttpClients {
            override fun httpClient() = error("not called")
            override fun webSocketClient() = sockets
            // The tests run the reset themselves, at the moment they choose.
            override val routeChanges = emptyFlow<Unit>()
            override fun routeGeneration() = this@NostrRelayStaleRouteSocketTest.routeGeneration.get()
            override suspend fun awaitRoute(timeoutMs: Long) = true
        },
        dispatcher = dispatcher,
    )

    @Test
    fun `a socket created while the route changes is dropped and its relay connects on the new route`() {
        manager.connect()
        // The route changes, and its reset runs, after the first socket was created on the old
        // route's client and before the manager has stored it.
        sockets.whileNextSocketIsCreated = {
            routeGeneration.incrementAndGet()
            manager.resetAllConnections()
        }
        dispatcher.scheduler.runCurrent()

        val oldRouteSocket = sockets.opened.first()
        assertTrue("the old route's socket was kept", oldRouteSocket.closed)
        val newRouteSockets = sockets.socketsTo(oldRouteSocket.url) - oldRouteSocket
        assertEquals("the relay did not connect again on the new route", 1, newRouteSockets.size)
        assertFalse(newRouteSockets.single().closed)

        // The old socket opening late changes nothing; the new one is the relay's connection.
        oldRouteSocket.open()
        assertFalse(relay(oldRouteSocket.url).isConnected)
        newRouteSockets.single().open()
        assertTrue(relay(oldRouteSocket.url).isConnected)
        assertEquals(
            NostrRelayManager.defaultRelays().toSet(),
            sockets.opened.filterNot { it.closed }.map { it.url }.toSet()
        )
        assertEquals(NostrRelayManager.defaultRelays().size, sockets.opened.count { !it.closed })
    }

    @Test
    fun `a socket that opens after the route changed is not counted as open and its relay reconnects`() {
        manager.connect()
        dispatcher.scheduler.runCurrent()
        val oldRouteSocket = sockets.opened.first()

        // The route has changed; the reset that follows has not run yet.
        routeGeneration.incrementAndGet()
        oldRouteSocket.open()

        assertTrue("the old route's socket stayed open", oldRouteSocket.closed)
        assertFalse(relay(oldRouteSocket.url).isConnected)
        assertFalse(manager.isConnected.value)

        dispatcher.scheduler.runCurrent()
        val newRouteSockets = sockets.socketsTo(oldRouteSocket.url) - oldRouteSocket
        assertEquals(1, newRouteSockets.size)
        newRouteSockets.single().open()
        assertTrue(relay(oldRouteSocket.url).isConnected)
    }

    @Test
    fun `nothing a relay says on an old route's socket is delivered`() {
        manager.connect()
        dispatcher.scheduler.runCurrent()
        val socket = sockets.opened.first()
        socket.open()
        val delivered = mutableListOf<String>()
        manager.subscribe(
            filter = NostrFilter(kinds = listOf(NostrKind.GEOHASH_PRESENCE)),
            id = "observer",
            handler = { delivered += it.id },
            observeOnly = true,
        )
        dispatcher.scheduler.runCurrent()
        val first = presenceEvent(createdAt = 1_800_000_000)
        val second = presenceEvent(createdAt = 1_800_000_001)

        socket.receive(eventFrame("observer", first))
        assertEquals(listOf(first.id), delivered)

        routeGeneration.incrementAndGet()
        socket.receive(eventFrame("observer", second))

        assertEquals("an event arrived over the old route", listOf(first.id), delivered)
        assertTrue(socket.closed)
    }

    private fun relay(url: String) = manager.getRelayStatuses().first { it.url == url }

    private fun presenceEvent(createdAt: Int): NostrEvent {
        val identity = NostrIdentity.fromSeed("stale-route-fixture")
        return NostrEvent(
            pubkey = identity.publicKeyHex,
            createdAt = createdAt,
            kind = NostrKind.GEOHASH_PRESENCE,
            tags = listOf(listOf("g", "s0000")),
            content = "",
        ).sign(identity.privateKeyHex)
    }

    private fun eventFrame(subscriptionId: String, event: NostrEvent) =
        """["EVENT","$subscriptionId",${event.toJsonString()}]"""
}
