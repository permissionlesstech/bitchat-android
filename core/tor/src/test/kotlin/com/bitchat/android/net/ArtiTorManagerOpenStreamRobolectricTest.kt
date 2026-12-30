package com.bitchat.android.net

import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Runs [ArtiTorManager.openStream] against a scripted SOCKS proxy on the loopback interface. */
@RunWith(RobolectricTestRunner::class)
class ArtiTorManagerOpenStreamRobolectricTest {
    private val tor = ArtiTorManager()

    @Test
    fun `the proxy gets the name to look up and the stream is closed after its answer`() = withProxy { proxy, address ->
        val stream = launch { tor.openStream(address, "relay.example", 443) }

        val request = withContext(Dispatchers.IO) {
            proxy.accept().use { client ->
                val request = client.readRequest()
                client.getOutputStream().write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                assertEquals("closed by the caller", -1, client.getInputStream().read())
                request
            }
        }

        assertEquals("relay.example", request)
        stream.join()
    }

    @Test
    fun `cancelling closes a stream that waits for an answer`() = withProxy { proxy, address ->
        val stream = launch { tor.openStream(address, "relay.example", 443) }

        withContext(Dispatchers.IO) {
            proxy.accept().use { client ->
                client.readRequest()
                stream.cancel()
                assertEquals("closed by the caller", -1, client.getInputStream().read())
            }
        }

        stream.join()
    }

    @Test
    fun `openStream authenticates via RFC 1929 when proxy demands username password`() = withProxy { proxy, address ->
        val secret = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        OkHttpProvider.configureSocksAuth(address.port, secret)
        try {
            val stream = launch { tor.openStream(address, "relay.example", 443) }
            val (pass, host) = withContext(Dispatchers.IO) {
                proxy.accept().use { client ->
                    client.soTimeout = TIMEOUT_MS
                    val input = DataInputStream(client.getInputStream())
                    assertEquals(5, input.readUnsignedByte())
                    input.skipBytes(input.readUnsignedByte())
                    client.getOutputStream().write(byteArrayOf(5, 2))
                    assertEquals(1, input.readUnsignedByte())
                    input.skipBytes(input.readUnsignedByte())
                    val pw = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                    client.getOutputStream().write(byteArrayOf(1, 0))
                    input.skipBytes(3)
                    assertEquals(3, input.readByte().toInt())
                    val target = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                    input.readUnsignedShort()
                    client.getOutputStream().write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                    pw to target
                }
            }
            assertEquals(secret, pass)
            assertEquals("relay.example", host)
            stream.join()
        } finally {
            OkHttpProvider.configureSocksAuth(0, null)
        }
    }

    private fun withProxy(test: suspend CoroutineScope.(ServerSocket, InetSocketAddress) -> Unit) =
        runBlocking {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { proxy ->
                proxy.soTimeout = TIMEOUT_MS
                withTimeout(TIMEOUT_MS.toLong()) {
                    test(proxy, InetSocketAddress(proxy.inetAddress, proxy.localPort))
                }
            }
        }

    /** Answers the SOCKS5 greeting and returns the host name of the connect request. */
    private fun Socket.readRequest(): String {
        soTimeout = TIMEOUT_MS
        val input = DataInputStream(getInputStream())
        input.readByte()
        input.skipBytes(input.readUnsignedByte())
        getOutputStream().write(byteArrayOf(5, 0))
        input.skipBytes(3)
        assertEquals("a name, not an address", 3, input.readByte().toInt())
        val host = ByteArray(input.readUnsignedByte()).also(input::readFully)
        input.readUnsignedShort()
        return String(host)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000
    }
}
