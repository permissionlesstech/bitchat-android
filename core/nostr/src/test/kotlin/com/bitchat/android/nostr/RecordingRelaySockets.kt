package com.bitchat.android.nostr

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.CopyOnWriteArrayList

/** Records sockets instead of opening them, so a test never reaches a relay. */
internal class RecordingSocketClient : OkHttpClient() {
    val opened = CopyOnWriteArrayList<RecordingSocket>()

    /** Runs once, while the next socket is being created: before the manager has stored it. */
    @Volatile
    var whileNextSocketIsCreated: (() -> Unit)? = null

    /** Runs once, inside the next close of any socket. */
    @Volatile
    var duringNextClose: (() -> Unit)? = null

    override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
        RecordingSocket(request, listener, this).also { socket ->
            opened += socket
            whileNextSocketIsCreated?.also { whileNextSocketIsCreated = null }?.invoke()
        }

    fun socketsTo(relayUrl: String): List<RecordingSocket> = opened.filter { it.url == relayUrl }

    /** Everything any socket was asked to send. */
    fun sentFrames(): List<String> = opened.flatMap { it.sent }
}

internal class RecordingSocket(
    private val request: Request,
    private val listener: WebSocketListener,
    private val client: RecordingSocketClient,
) : WebSocket {
    // OkHttp turns ws/wss request URLs into http/https.
    val url: String = request.url.toString().replaceFirst("https://", "wss://").trimEnd('/')
    val sent = CopyOnWriteArrayList<String>()

    @Volatile
    var closed = false
        private set

    /** The relay accepts the connection. */
    fun open() = listener.onOpen(
        this,
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()
    )

    /** The relay sends [text]. */
    fun receive(text: String) = listener.onMessage(this, text)

    override fun request(): Request = request
    override fun queueSize(): Long = 0

    // Like OkHttp's, a closed socket takes nothing more.
    override fun send(text: String): Boolean = !closed && sent.add(text)
    override fun send(bytes: ByteString): Boolean = !closed

    override fun close(code: Int, reason: String?): Boolean {
        closed = true
        client.duringNextClose?.also { client.duringNextClose = null }?.invoke()
        return true
    }

    override fun cancel() {
        closed = true
    }
}
