package com.bitchat.android.nostr

import android.app.Application
import com.bitchat.android.net.ArtiTorManager
import okhttp3.WebSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies that [NostrRelayManager] retires sockets created under an older Tor route generation
 * and never transmits frames on a stale-route WebSocket.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NostrRelayStaleRouteSocketTest {

    private lateinit var app: Application
    private lateinit var manager: NostrRelayManager

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        manager = NostrRelayManager.getInstance(app)
    }

    @Test
    fun `sendOnCurrentRoute closes stale socket and refuses transmission after route bump`() {
        val relayUrl = "wss://relay.synthetic.example"
        val ws = mock<WebSocket>()
        whenever(ws.send(any<String>())).thenReturn(true)

        val currentGen = ArtiTorManager.getInstance().routeGeneration()
        val staleGen = currentGen - 1L

        val connectionsField = NostrRelayManager::class.java.getDeclaredField("connections")
        connectionsField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val connections = connectionsField.get(manager) as MutableMap<String, WebSocket>

        val socketRoutesField = NostrRelayManager::class.java.getDeclaredField("socketRoutes")
        socketRoutesField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val socketRoutes = socketRoutesField.get(manager) as MutableMap<WebSocket, Long>

        connections[relayUrl] = ws
        socketRoutes[ws] = staleGen

        val sendMethod = NostrRelayManager::class.java.getDeclaredMethod(
            "sendOnCurrentRoute",
            String::class.java,
            WebSocket::class.java,
            String::class.java
        )
        sendMethod.isAccessible = true

        val sent = sendMethod.invoke(manager, relayUrl, ws, """["REQ","sub1",{}]""") as Boolean

        assertFalse("Stale-route socket must not transmit", sent)
        verify(ws, never()).send(any<String>())
        verify(ws).cancel()
        assertFalse(connections.containsKey(relayUrl))
        assertFalse(socketRoutes.containsKey(ws))
    }

    @Test
    fun `sendOnCurrentRoute transmits when socket matches current route generation`() {
        val relayUrl = "wss://relay-fresh.synthetic.example"
        val ws = mock<WebSocket>()
        whenever(ws.send(any<String>())).thenReturn(true)

        val currentGen = ArtiTorManager.getInstance().routeGeneration()

        val connectionsField = NostrRelayManager::class.java.getDeclaredField("connections")
        connectionsField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val connections = connectionsField.get(manager) as MutableMap<String, WebSocket>

        val socketRoutesField = NostrRelayManager::class.java.getDeclaredField("socketRoutes")
        socketRoutesField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val socketRoutes = socketRoutesField.get(manager) as MutableMap<WebSocket, Long>

        connections[relayUrl] = ws
        socketRoutes[ws] = currentGen

        val sendMethod = NostrRelayManager::class.java.getDeclaredMethod(
            "sendOnCurrentRoute",
            String::class.java,
            WebSocket::class.java,
            String::class.java
        )
        sendMethod.isAccessible = true

        val payload = """["REQ","sub2",{}]"""
        val sent = sendMethod.invoke(manager, relayUrl, ws, payload) as Boolean

        assertTrue("Current-route socket must transmit", sent)
        verify(ws).send(payload)
        assertEquals(ws, connections.remove(relayUrl))
        socketRoutes.remove(ws)
    }
}
