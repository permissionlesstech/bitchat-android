package com.bitchat.android.net

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class OkHttpProviderTest {

    @Test
    fun `reset clears cached clients without changing the route`() {
        OkHttpProvider.reset()
        val cachedHttp = OkHttpProvider.routedHttpClient()
        val cachedWebSocket = OkHttpProvider.webSocketClient()

        OkHttpProvider.reset()

        val rebuiltHttp = OkHttpProvider.routedHttpClient()
        val rebuiltWebSocket = OkHttpProvider.webSocketClient()
        assertEquals(cachedHttp.route, rebuiltHttp.route)
        assertNotSame(cachedHttp.client, rebuiltHttp.client)
        assertNotSame(cachedWebSocket, rebuiltWebSocket)
    }

    @Test
    fun `webSocketClient configures periodic ping interval for background liveness`() {
        OkHttpProvider.reset()
        val wsClient = OkHttpProvider.webSocketClient()

        assertEquals(
            (OkHttpProvider.WEBSOCKET_PING_INTERVAL_SECONDS * 1_000L).toInt(),
            wsClient.pingIntervalMillis
        )
    }

    @Test
    fun `cold start before tor init builds fail closed TOR client that refuses direct traffic`() {
        OkHttpProvider.reset()
        val routed = OkHttpProvider.routedHttpClient()

        assertEquals(OkHttpProvider.Route.TOR, routed.route)
        val proxy = routed.client.proxy
        assertNotNull(proxy)
        assertEquals(Proxy.Type.SOCKS, proxy!!.type())

        val acceptedConnections = AtomicInteger(0)
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val acceptThread = Thread {
                try {
                    server.accept().use {
                        acceptedConnections.incrementAndGet()
                    }
                } catch (_: IOException) {
                }
            }.apply { isDaemon = true; start() }

            val request = Request.Builder()
                .url("http://127.0.0.1:${server.localPort}/ping")
                .build()
            try {
                routed.client.newCall(request).execute().close()
                fail("Expected fail-closed client to reject request before Tor init")
            } catch (_: IOException) {
                // Expected: fail-closed SOCKS proxy prevents direct connection.
            } finally {
                server.close()
                acceptThread.join(1_000L)
            }
        }
        assertTrue(
            "Fail-closed client must not open a direct connection",
            acceptedConnections.get() == 0
        )
    }

    @Test
    fun `webSocketClient disables redirects and pins direct DNS to PublicInternet`() = runTest {
        val instance = ArtiTorManager::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
        val previous = instance.get(null)
        try {
            val direct = ArtiTorManager()
            direct.applyMode(ApplicationProvider.getApplicationContext(), TorMode.OFF)
            instance.set(null, direct)
            OkHttpProvider.reset()
            assertEquals(OkHttpProvider.Route.DIRECT, OkHttpProvider.routedHttpClient().route)
            val wsClient = OkHttpProvider.webSocketClient()

            assertFalse(wsClient.followRedirects)
            assertFalse(wsClient.followSslRedirects)
            assertSame(PublicInternet.dns, wsClient.dns)
        } finally {
            instance.set(null, previous)
            OkHttpProvider.reset()
        }
    }
}
