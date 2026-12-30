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

    @Test
    fun `routedHttpClient authenticates via RFC 1929 on bound loopback port and withholds secret elsewhere`() {
        val instance = ArtiTorManager::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
        val socksField = ArtiTorManager::class.java.getDeclaredField("socksAddr").apply { isAccessible = true }
        val previous = instance.get(null)
        val secret = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 5_000
            val port = server.localPort
            try {
                val tor = ArtiTorManager()
                socksField.set(tor, java.net.InetSocketAddress("127.0.0.1", port))
                instance.set(null, tor)
                OkHttpProvider.configureSocksAuth(port, secret)

                var observedGreetingVer = -1
                var offeredRfc1929 = false
                var observedAuthVer = -1
                var observedUser = ""
                var observedPass = ""
                var proxyFailure: Throwable? = null
                val proxyThread = Thread {
                    try {
                        server.accept().use { sock ->
                            sock.soTimeout = 5_000
                            val input = java.io.DataInputStream(sock.getInputStream())
                            val out = sock.getOutputStream()
                            observedGreetingVer = input.readUnsignedByte()
                            val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
                            offeredRfc1929 = methods.contains(2.toByte())
                            out.write(byteArrayOf(5, 2))
                            observedAuthVer = input.readUnsignedByte()
                            observedUser = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                            observedPass = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                            out.write(byteArrayOf(1, 0))
                            input.skipBytes(4)
                            val hostLen = input.readUnsignedByte()
                            input.skipBytes(hostLen + 2)
                            out.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray())
                            out.flush()
                        }
                    } catch (t: Throwable) {
                        proxyFailure = t
                    }
                }.apply { isDaemon = true; start() }

                val response = OkHttpProvider.httpClient()
                    .newCall(Request.Builder().url("http://relay.example/ping").build())
                    .execute()
                assertEquals(200, response.code)
                response.close()
                proxyThread.join(5_000L)
                assertFalse(proxyThread.isAlive)
                proxyFailure?.let { throw it }

                assertEquals(5, observedGreetingVer)
                assertTrue(offeredRfc1929)
                assertEquals(1, observedAuthVer)
                assertEquals("bitchat", observedUser)
                assertEquals(secret, observedPass)
                assertEquals(
                    null,
                    java.net.Authenticator.requestPasswordAuthentication(
                        "127.0.0.1",
                        InetAddress.getLoopbackAddress(),
                        port + 1,
                        "SOCKS5",
                        "SOCKS authentication",
                        null
                    )
                )
                assertEquals(
                    null,
                    java.net.Authenticator.requestPasswordAuthentication(
                        "192.0.2.1",
                        InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1)),
                        port,
                        "SOCKS5",
                        "SOCKS authentication",
                        null
                    )
                )
                assertEquals(
                    null,
                    java.net.Authenticator.requestPasswordAuthentication(
                        "127.0.0.1",
                        InetAddress.getLoopbackAddress(),
                        port,
                        "http",
                        "realm",
                        "Basic"
                    )
                )
            } finally {
                OkHttpProvider.configureSocksAuth(0, null)
                instance.set(null, previous)
                OkHttpProvider.reset()
            }
        }
    }
}
