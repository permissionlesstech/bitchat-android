package com.bitchat.android.net

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Connects to a host through Tor and hangs up, so that Arti reports how it went. */
internal object TorStreamProbe {
    private const val TRY_CIRCUIT_TIMEOUT_MS = 20_000

    /** Cancelling it closes the socket, because a blocking connect ignores cancellation. */
    suspend fun open(socks: InetSocketAddress, host: String, port: Int) {
        withContext(Dispatchers.IO) {
            Socket(Proxy(Proxy.Type.SOCKS, socks)).use { socket ->
                val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        socket.close()
                    }
                }
                try {
                    // Unresolved, so that the exit looks up the name and not this phone.
                    socket.connect(InetSocketAddress.createUnresolved(host, port), TRY_CIRCUIT_TIMEOUT_MS)
                } catch (_: IOException) {
                } finally {
                    closer.cancel()
                }
            }
        }
    }
}
