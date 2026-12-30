package com.bitchat.android.net

import okhttp3.OkHttpClient
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Centralized OkHttp provider to ensure all network traffic honors Tor settings.
 */
object OkHttpProvider {
    enum class Route {
        DIRECT,
        TOR
    }

    data class RoutedClient(
        val client: OkHttpClient,
        val route: Route
    )

    private data class SocksCredentials(
        val port: Int,
        val secret: String
    )

    private const val SOCKS_AUTH_USER = "bitchat"

    private val httpClientRef = AtomicReference<RoutedClient?>(null)
    private val wsClientRef = AtomicReference<OkHttpClient?>(null)
    private val clientLock = Any()

    @Volatile
    private var activeSocksCredentials: SocksCredentials? = null
    private var authenticatorInstalled = false

    private val loopbackSocksAuthenticator = object : Authenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? {
            val creds = activeSocksCredentials ?: return null
            if (creds.port !in 1..65535 || requestingPort != creds.port) return null
            if (requestingURL != null || requestingScheme != null) return null
            val protocol = requestingProtocol ?: return null
            if (!protocol.startsWith("SOCKS", ignoreCase = true)) return null
            val site = requestingSite
            val isLoopback = if (site != null) {
                site.isLoopbackAddress
            } else {
                requestingHost == "127.0.0.1" ||
                    requestingHost == "::1" ||
                    requestingHost.equals("localhost", ignoreCase = true)
            }
            if (!isLoopback) return null
            return PasswordAuthentication(SOCKS_AUTH_USER, creds.secret.toCharArray())
        }
    }

    internal fun configureSocksAuth(port: Int, secret: String?) {
        val updated = if (port in 1..65535 && !secret.isNullOrEmpty()) {
            SocksCredentials(port, secret)
        } else {
            null
        }
        var evictedHttp: OkHttpClient? = null
        var evictedWs: OkHttpClient? = null
        synchronized(clientLock) {
            if (updated != null && !authenticatorInstalled) {
                Authenticator.setDefault(loopbackSocksAuthenticator)
                authenticatorInstalled = true
            }
            if (activeSocksCredentials == updated) return
            activeSocksCredentials = updated
            evictedHttp = httpClientRef.getAndSet(null)?.client
            evictedWs = wsClientRef.getAndSet(null)
        }
        evictedHttp?.connectionPool?.evictAll()
        evictedWs?.connectionPool?.evictAll()
    }

    fun reset() {
        var evictedHttp: OkHttpClient? = null
        var evictedWs: OkHttpClient? = null
        synchronized(clientLock) {
            evictedHttp = httpClientRef.getAndSet(null)?.client
            evictedWs = wsClientRef.getAndSet(null)
        }
        evictedHttp?.connectionPool?.evictAll()
        evictedWs?.connectionPool?.evictAll()
    }

    fun httpClient(): OkHttpClient = routedHttpClient().client

    /**
     * Returns the client and the route it was actually built with as one snapshot.
     *
     * The selected Tor mode can change while an existing client is still cached. Consumers that
     * key cooldowns by network identity must use this value rather than re-reading the preference.
     */
    fun routedHttpClient(): RoutedClient {
        httpClientRef.get()?.let { return it }
        return synchronized(clientLock) {
            httpClientRef.get() ?: run {
                val (builder, route) = baseBuilderForCurrentProxy()
                val client = builder
                    .callTimeout(15, TimeUnit.SECONDS)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build()
                RoutedClient(client, route).also(httpClientRef::set)
            }
        }
    }

    internal const val WEBSOCKET_PING_INTERVAL_SECONDS = 45L

    fun webSocketClient(): OkHttpClient {
        wsClientRef.get()?.let { return it }
        return synchronized(clientLock) {
            wsClientRef.get() ?: run {
                val (builder, route) = baseBuilderForCurrentProxy()
                val connectTimeoutSec = if (route == Route.TOR) 20L else 10L
                builder
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .apply {
                        if (route == Route.DIRECT) {
                            dns(PublicInternet.dns)
                        }
                    }
                    .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.SECONDS)
                    .writeTimeout(10, TimeUnit.SECONDS)
                    // Periodic RFC 6455 pings detect silently dead NAT/Tor sockets in background.
                    .pingInterval(WEBSOCKET_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
                    .build()
                    .also(wsClientRef::set)
            }
        }
    }

    private fun baseBuilderForCurrentProxy(): Pair<OkHttpClient.Builder, Route> {
        val builder = OkHttpClient.Builder()
        val torProvider = ArtiTorManager.getInstance()
        val socks: InetSocketAddress? = torProvider.currentSocksAddress()
        // If a SOCKS address is defined, always use it. TorProvider returns a fail-closed loopback
        // address (port 0) until Arti binds and authenticates its listener, preventing direct leaks.
        if (socks != null) {
            val proxy = Proxy(Proxy.Type.SOCKS, socks)
            builder.proxy(proxy)
        }
        return builder to if (socks == null) Route.DIRECT else Route.TOR
    }
}
