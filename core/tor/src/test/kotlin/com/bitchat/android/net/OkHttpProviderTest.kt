package com.bitchat.android.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
    fun `webSocketClient disables redirects and pins direct DNS to PublicInternet`() {
        OkHttpProvider.reset()
        assertEquals(OkHttpProvider.Route.DIRECT, OkHttpProvider.routedHttpClient().route)
        val wsClient = OkHttpProvider.webSocketClient()

        assertFalse(wsClient.followRedirects)
        assertFalse(wsClient.followSslRedirects)
        assertSame(PublicInternet.dns, wsClient.dns)
    }
}
