package com.bitchat.android.nostr

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NostrRelayManagerCustomRelaysRobolectricTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val factory = FakeWebSocketFactory()
    private lateinit var manager: NostrRelayManager
    private lateinit var context: Context

    @Before
    fun setUp() {
        NostrRelaySettings.resetForTests()
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("nostr_relay_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        NostrRelaySettings.init(context)
        manager = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { 1_000L },
            awaitTorRoute = { true }
        )
    }

    @After
    fun tearDown() {
        NostrRelaySettings.reset()
        NostrRelaySettings.resetForTests()
        LiveLocationPrivacyGate.update(false)
        scope.cancel()
    }

    @Test
    fun `connected custom relay counts as DM relay and confirms publish when defaults are offline`() {
        val customUrl = "wss://custom.example.org"
        assertTrue(
            NostrRelaySettings.add(customUrl, NostrRelayManager.builtInRelayUrls)
                is NostrRelaySettings.AddResult.Success
        )
        manager.syncCustomRelays()
        manager.connect()
        dispatcher.scheduler.runCurrent()

        // Only open the custom relay socket; leave all built-in defaults disconnected.
        val customSocket = factory.sockets.single { it.url == customUrl }
        customSocket.open()

        assertTrue(manager.isDirectMessageRelayConnected)

        val event = sampleEvent("custom-confirmed-1")
        var confirmed: Boolean? = null
        manager.sendEventConfirmed(event) { accepted -> confirmed = accepted }
        dispatcher.scheduler.runCurrent()

        assertTrue(customSocket.sentMessages.any { it.contains(event.id) })
        customSocket.receive("""["OK","${event.id}",true,""]""")
        assertEquals(true, confirmed)
    }

    @Test
    fun `sendEventToDirectMessageRelays includes custom relays`() {
        val customUrl = "wss://escape.example.org"
        NostrRelaySettings.add(customUrl, NostrRelayManager.builtInRelayUrls)
        manager.syncCustomRelays()
        manager.connect()
        dispatcher.scheduler.runCurrent()

        val customSocket = factory.sockets.single { it.url == customUrl }
        customSocket.open()

        val event = sampleEvent("custom-dm-fanout-1")
        manager.sendEventToDirectMessageRelays(event)
        dispatcher.scheduler.runCurrent()

        assertTrue(customSocket.sentMessages.any { it.contains(event.id) })
    }

    @Test
    fun `releaseRelays does not tear down configured custom relays`() {
        val customUrl = "wss://keep-me.example.org"
        NostrRelaySettings.add(customUrl, NostrRelayManager.builtInRelayUrls)
        manager.syncCustomRelays()
        manager.connect()
        dispatcher.scheduler.runCurrent()

        val customSocket = factory.sockets.single { it.url == customUrl }
        customSocket.open()

        manager.releaseRelays(listOf(customUrl))

        assertFalse(customSocket.closed)
        assertTrue(manager.getRelayStatuses().any { it.url == customUrl && it.isConnected })
    }

    @Test
    fun `clearAllOnPanic clears tracked custom relays even when called outside ChatViewModel`() {
        val customUrl = "wss://panic-clear.example.org"
        NostrRelaySettings.add(customUrl, NostrRelayManager.builtInRelayUrls)
        manager.syncCustomRelays()
        manager.connect()
        dispatcher.scheduler.runCurrent()

        val customSocket = factory.sockets.single { it.url == customUrl }
        customSocket.open()
        assertTrue(manager.isDirectMessageRelayConnected)

        // Call clearAllOnPanic directly without invoking ChatViewModel or NostrRelaySettings.reset.
        manager.clearAllOnPanic(reconnect = false)
        dispatcher.scheduler.runCurrent()

        assertTrue(customSocket.closed)
        assertFalse(manager.getRelayStatuses().any { it.url == customUrl })
        assertFalse(
            manager.isDirectMessageRelayConnected(
                listOf(NostrRelayManager.Relay(url = customUrl, isConnected = true))
            )
        )
    }

    @Test
    fun `adding a custom relay already held for a geohash publishes DM connectivity`() {
        val geoUrl = "wss://geo-and-custom.example.org"
        val geoManager = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { 1_000L },
            awaitTorRoute = { true },
            closestRelaysForGeohash = { _, _ -> listOf(geoUrl) }
        )
        geoManager.connect()
        dispatcher.scheduler.runCurrent()
        geoManager.ensureGeohashRelaysConnected("u4pruy", nRelays = 1, includeDefaults = false)
        dispatcher.scheduler.runCurrent()

        val geoSocket = factory.sockets.single { it.url == geoUrl }
        geoSocket.open()
        dispatcher.scheduler.runCurrent()
        assertFalse(geoManager.isDirectMessageRelayConnected)

        val snapshots = mutableListOf<List<NostrRelayManager.Relay>>()
        val collectJob = scope.launch { geoManager.relays.collect { snapshots += it } }
        dispatcher.scheduler.runCurrent()
        val before = snapshots.size

        assertTrue(
            NostrRelaySettings.add(geoUrl, NostrRelayManager.builtInRelayUrls)
                is NostrRelaySettings.AddResult.Success
        )
        geoManager.syncCustomRelays()
        dispatcher.scheduler.runCurrent()

        assertTrue(geoManager.isDirectMessageRelayConnected)
        assertTrue(snapshots.size > before)
        assertTrue(snapshots.last().any { it.url == geoUrl && it.isConnected && it.isDirectMessageRelay })
        collectJob.cancel()
    }

    @Test
    fun `removing a custom relay restores live-location gating`() {
        val liveUrl = "wss://live-custom.example.org"
        val geoManager = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { 1_000L },
            awaitTorRoute = { true },
            closestRelaysForGeohash = { _, _ -> listOf(liveUrl) }
        )
        geoManager.connect()
        dispatcher.scheduler.runCurrent()

        LiveLocationPrivacyGate.update(true)
        val liveToken = requireNotNull(LiveLocationPrivacyGate.captureToken())
        geoManager.ensureGeohashRelaysConnected(
            geohash = "u4pruy",
            nRelays = 1,
            includeDefaults = false,
            liveLocationToken = liveToken
        )
        dispatcher.scheduler.runCurrent()
        val liveSocket = factory.sockets.single { it.url == liveUrl }
        liveSocket.open()

        assertTrue(
            NostrRelaySettings.add(liveUrl, NostrRelayManager.builtInRelayUrls)
                is NostrRelaySettings.AddResult.Success
        )
        geoManager.syncCustomRelays()
        dispatcher.scheduler.runCurrent()

        NostrRelaySettings.remove(liveUrl)
        geoManager.syncCustomRelays()
        dispatcher.scheduler.runCurrent()
        assertFalse(liveSocket.closed)

        LiveLocationPrivacyGate.update(false)
        dispatcher.scheduler.runCurrent()

        assertTrue(liveSocket.closed)
        assertFalse(geoManager.getRelayStatuses().any { it.url == liveUrl })
    }

    @Test
    fun `custom relay OK does not confirm when confirmation is limited to default relays`() {
        val customUrl = "wss://crew-custom.example.org"
        NostrRelaySettings.add(customUrl, NostrRelayManager.builtInRelayUrls)
        manager.syncCustomRelays()
        manager.connect()
        dispatcher.scheduler.runCurrent()

        val customSocket = factory.sockets.single { it.url == customUrl }
        customSocket.open()

        val event = sampleEvent("crew-default-confirm-1")
        var confirmed: Boolean? = null
        manager.sendEventConfirmed(
            event,
            confirmRelayUrls = NostrRelayManager.defaultRelays()
        ) { accepted -> confirmed = accepted }
        dispatcher.scheduler.runCurrent()

        assertTrue(customSocket.sentMessages.any { it.contains(event.id) })
        customSocket.receive("""["OK","${event.id}",true,""]""")
        assertEquals(false, confirmed)
    }

    @Test
    fun `default relay recovery is visible separately from a still-connected custom relay`() {
        val customUrl = "wss://crew-custom-watch.example.org"
        NostrRelaySettings.add(customUrl, NostrRelayManager.builtInRelayUrls)
        manager.syncCustomRelays()
        manager.connect()
        dispatcher.scheduler.runCurrent()

        factory.sockets.single { it.url == customUrl }.open()
        assertTrue(manager.isDirectMessageRelayConnected)
        assertFalse(manager.isDefaultRelayConnected())

        factory.sockets.first { it.url in NostrRelayManager.builtInRelayUrls }.open()
        assertTrue(manager.isDefaultRelayConnected())
    }

    @Test
    fun `connecting recipient inbox is queued even when that URL is also a custom relay`() {
        val customUrl = "wss://inbox-custom.example.org"
        NostrRelaySettings.add(customUrl, NostrRelayManager.builtInRelayUrls)
        manager.syncCustomRelays()
        manager.connect()
        dispatcher.scheduler.runCurrent()

        factory.sockets.first { it.url in NostrRelayManager.builtInRelayUrls }.open()
        val customSocket = factory.sockets.single { it.url == customUrl }

        val event = sampleEvent("custom-inbox-queue-1")
        manager.sendEventConfirmed(
            event,
            extraRelayUrls = listOf(customUrl)
        ) { }
        dispatcher.scheduler.runCurrent()

        customSocket.open()
        dispatcher.scheduler.runCurrent()
        assertTrue(customSocket.sentMessages.any { it.contains(event.id) })
    }

    @Test
    fun `removing a custom relay keeps a queued recipient inbox on that URL`() {
        val customUrl = "wss://inbox-keep.example.org"
        NostrRelaySettings.add(customUrl, NostrRelayManager.builtInRelayUrls)
        manager.syncCustomRelays()
        manager.connect()
        dispatcher.scheduler.runCurrent()

        factory.sockets.first { it.url in NostrRelayManager.builtInRelayUrls }.open()
        val customSocket = factory.sockets.single { it.url == customUrl }

        val event = sampleEvent("custom-inbox-keep-1")
        manager.sendEventConfirmed(
            event,
            extraRelayUrls = listOf(customUrl)
        ) { }
        dispatcher.scheduler.runCurrent()

        NostrRelaySettings.remove(customUrl)
        manager.syncCustomRelays()
        dispatcher.scheduler.runCurrent()

        assertFalse(customSocket.closed)
        customSocket.open()
        dispatcher.scheduler.runCurrent()
        assertTrue(customSocket.sentMessages.any { it.contains(event.id) })
    }

    @Test
    fun `advertised DM relays include a public custom URL and skip an onion`() {
        val publicUrl = "wss://public-custom.example.org"
        val onionUrl = "wss://hidden.onion"
        assertTrue(
            NostrRelaySettings.add(publicUrl, NostrRelayManager.builtInRelayUrls)
                is NostrRelaySettings.AddResult.Success
        )
        assertTrue(
            NostrRelaySettings.add(onionUrl, NostrRelayManager.builtInRelayUrls)
                is NostrRelaySettings.AddResult.Success
        )
        manager.syncCustomRelays()

        val advertised = manager.advertisedDirectMessageRelays()
        assertTrue(publicUrl in advertised)
        assertFalse(advertised.any { it.contains(".onion") })
        assertTrue(NostrRelayManager.defaultRelays().all { it in advertised })
    }

    @Test
    fun `removing a custom relay releases it after a temporary lease ends`() {
        val leasedUrl = "wss://leased-custom.example.org"
        val leaseManager = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { 1_000L },
            awaitTorRoute = { true },
            closestRelaysForGeohash = { _, _ -> listOf(leasedUrl) }
        )
        leaseManager.connect()
        dispatcher.scheduler.runCurrent()
        leaseManager.acquireGeohashRelayLease(
            leaseKey = "mesh-bridge-rendezvous",
            geohashes = listOf("u4pruy"),
            nRelays = 1,
            includeDefaults = false,
            liveLocationToken = null
        )
        dispatcher.scheduler.runCurrent()
        val leasedSocket = factory.sockets.single { it.url == leasedUrl }
        leasedSocket.open()

        assertTrue(
            NostrRelaySettings.add(leasedUrl, NostrRelayManager.builtInRelayUrls)
                is NostrRelaySettings.AddResult.Success
        )
        leaseManager.syncCustomRelays()
        dispatcher.scheduler.runCurrent()

        NostrRelaySettings.remove(leasedUrl)
        leaseManager.syncCustomRelays()
        dispatcher.scheduler.runCurrent()
        assertFalse(leasedSocket.closed)

        leaseManager.releaseRelayLease("mesh-bridge-rendezvous")
        dispatcher.scheduler.runCurrent()
        assertTrue(leasedSocket.closed)
        assertFalse(leaseManager.getRelayStatuses().any { it.url == leasedUrl })
    }

    private fun sampleEvent(id: String): NostrEvent = NostrEvent(
        id = id,
        pubkey = "a".repeat(64),
        createdAt = 1_750_000_000,
        kind = NostrKind.GIFT_WRAP,
        tags = emptyList(),
        content = "payload",
        sig = "b".repeat(128)
    )

    private class FakeWebSocketFactory : WebSocket.Factory {
        val sockets = CopyOnWriteArrayList<FakeWebSocket>()

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val url = request.url.toString().replaceFirst("https://", "wss://").trimEnd('/')
            val socket = FakeWebSocket(url, request, listener)
            sockets += socket
            return socket
        }
    }

    private class FakeWebSocket(
        val url: String,
        private val req: Request,
        private val listener: WebSocketListener
    ) : WebSocket {
        val sentMessages = CopyOnWriteArrayList<String>()
        @Volatile var closed = false

        fun open() {
            val response = Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(this, response)
        }

        fun receive(text: String) {
            listener.onMessage(this, text)
        }

        override fun request(): Request = req
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean {
            sentMessages += text
            return true
        }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }
        override fun cancel() {
            closed = true
        }
    }
}
