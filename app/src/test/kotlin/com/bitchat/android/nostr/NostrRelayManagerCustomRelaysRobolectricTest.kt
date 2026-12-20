package com.bitchat.android.nostr

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
