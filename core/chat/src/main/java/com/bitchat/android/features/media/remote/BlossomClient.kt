package com.bitchat.android.features.media.remote

import com.bitchat.android.features.media.remote.RemoteMediaException.Reason
import com.bitchat.android.net.PublicInternet
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrHttpClients
import com.bitchat.android.nostr.NostrIdentity
import com.bitchat.android.nostr.NostrKind
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * Stores and fetches opaque blobs on public Blossom servers (BUD-01, BUD-02).
 *
 * Every request uses the app's Tor-aware client and waits for Tor when it is enabled, so nothing
 * here can fall back to a direct connection. There is no default client: the caller hands in the
 * app's, as for relay traffic.
 */
internal class BlossomClient(
    private val servers: List<String> = DEFAULT_SERVERS,
    private val sharedHttpClient: () -> OkHttpClient,
    private val awaitRoute: suspend () -> Boolean,
    private val validateUrl: (String) -> HttpUrl? = PublicInternet::httpsUrl,
    private val dns: Dns = PublicInternet.dns
) {
    /** The client the app binds for Nostr, which routes through Tor when Tor is on. */
    constructor(clients: NostrHttpClients) : this(
        sharedHttpClient = clients::httpClient,
        awaitRoute = { clients.awaitRoute(ROUTE_TIMEOUT_MS) }
    )

    /** Tried first next time, so one broken default does not slow down every upload. */
    @Volatile
    private var lastWorkingServer: String? = null

    /** Uploads [blob] to the first server that accepts it and returns its download URL. */
    suspend fun upload(
        blob: ByteArray,
        sha256: String,
        onProgress: (sentBytes: Long) -> Unit
    ): String {
        val http = httpClient()
        var lastError: IOException? = null
        for (server in servers.sortedByDescending { it == lastWorkingServer }) {
            try {
                return uploadTo(http, server, blob, sha256, onProgress)
                    .also { lastWorkingServer = server }
            } catch (error: IOException) {
                lastError = error
            }
        }
        throw RemoteMediaException(Reason.SERVER_UNREACHABLE, lastError)
    }

    suspend fun download(url: String, maxBytes: Int): ByteArray {
        val http = httpClient()
        var target = validateUrl(url) ?: throw RemoteMediaException(Reason.FAILED_SAFETY_CHECK)
        // Servers may redirect to a CDN. Each hop is validated here because OkHttp would not.
        repeat(MAX_REDIRECTS + 1) {
            val request = Request.Builder().url(target).build()
            val result = try {
                http.execute(request) { response -> readDownload(response, maxBytes) }
            } catch (error: RemoteMediaException) {
                throw error
            } catch (error: IOException) {
                throw RemoteMediaException(Reason.SERVER_UNREACHABLE, error)
            }
            when (result) {
                is Download.Body -> return result.bytes
                is Download.Redirect -> target = result.target
            }
        }
        throw RemoteMediaException(Reason.SERVER_UNREACHABLE)
    }

    private sealed interface Download {
        class Body(val bytes: ByteArray) : Download
        class Redirect(val target: HttpUrl) : Download
    }

    private fun readDownload(response: Response, maxBytes: Int): Download = when {
        response.isRedirect -> {
            val location = response.header("Location")?.let(response.request.url::resolve)
            Download.Redirect(
                location?.let { validateUrl(it.toString()) }
                    ?: throw RemoteMediaException(Reason.FAILED_SAFETY_CHECK)
            )
        }
        response.code == 404 || response.code == 410 ->
            throw RemoteMediaException(Reason.NO_LONGER_AVAILABLE)
        !response.isSuccessful -> throw RemoteMediaException(Reason.SERVER_UNREACHABLE)
        else -> Download.Body(
            response.readAtMost(maxBytes)
                ?: throw RemoteMediaException(Reason.FAILED_SAFETY_CHECK)
        )
    }

    private suspend fun uploadTo(
        http: OkHttpClient,
        server: String,
        blob: ByteArray,
        sha256: String,
        onProgress: (Long) -> Unit
    ): String {
        val request = Request.Builder()
            .url("$server/upload")
            .header("Authorization", uploadAuthorization(sha256))
            .put(BlobBody(blob, onProgress))
            .build()
        return http.execute(request) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val json = response.readAtMost(MAX_UPLOAD_RESPONSE_BYTES)?.let(::parseJsonObject)
                ?: throw IOException("Oversized server response")
            val storedHash = json.string("sha256")
            if (storedHash != null && !storedHash.equals(sha256, ignoreCase = true)) {
                throw IOException("Server stored different bytes")
            }
            json.string("url")?.takeIf { validateUrl(it) != null }
                ?: throw IOException("Server returned no usable URL")
        }
    }

    /**
     * Signed with a key used for this one request. Servers require a signature, but must not learn
     * the user's Nostr identity or be able to link two uploads.
     */
    private fun uploadAuthorization(sha256: String): String {
        val identity = NostrIdentity.generate()
        val now = System.currentTimeMillis() / 1000
        val event = identity.signEvent(
            NostrEvent(
                pubkey = identity.publicKeyHex,
                createdAt = now.toInt(),
                kind = NostrKind.BLOSSOM_AUTH,
                tags = listOf(
                    listOf("t", "upload"),
                    listOf("x", sha256),
                    listOf("expiration", (now + AUTHORIZATION_LIFETIME_SECONDS).toString())
                ),
                content = "Upload blob"
            )
        )
        val json = event.toJsonString().toByteArray(Charsets.UTF_8)
        return "Nostr " + Base64.getEncoder().encodeToString(json)
    }

    private suspend fun httpClient(): OkHttpClient {
        if (!awaitRoute()) throw RemoteMediaException(Reason.TOR_NOT_READY)
        return sharedHttpClient().newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(dns)
            .connectTimeout(IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    private class BlobBody(
        private val blob: ByteArray,
        private val onProgress: (Long) -> Unit
    ) : RequestBody() {
        override fun contentType() = OCTET_STREAM
        override fun contentLength() = blob.size.toLong()
        override fun writeTo(sink: BufferedSink) {
            var offset = 0
            while (offset < blob.size) {
                val count = minOf(UPLOAD_CHUNK_BYTES, blob.size - offset)
                sink.write(blob, offset, count)
                sink.flush()
                offset += count
                onProgress(offset.toLong())
            }
        }
    }

    companion object {
        /** Public servers known to accept `application/octet-stream`. Same list and order as iOS. */
        val DEFAULT_SERVERS = listOf(
            "https://nostr.download",
            "https://blossom.ditto.pub",
            "https://blossom.yakihonne.com",
            "https://blossom.data.haus"
        )
        private val OCTET_STREAM = "application/octet-stream".toMediaType()
        private const val MAX_REDIRECTS = 3
        private const val MAX_UPLOAD_RESPONSE_BYTES = 64 * 1024
        private const val UPLOAD_CHUNK_BYTES = 16 * 1024
        private const val AUTHORIZATION_LIFETIME_SECONDS = 5 * 60L
        private const val ROUTE_TIMEOUT_MS = 45_000L
        private const val IDLE_TIMEOUT_SECONDS = 45L
        private const val CALL_TIMEOUT_SECONDS = 5 * 60L
    }
}

private fun parseJsonObject(bytes: ByteArray): JsonObject = try {
    JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject
} catch (error: RuntimeException) {
    throw IOException("Malformed server response", error)
}

private fun JsonObject.string(name: String): String? =
    get(name)?.takeIf { it.isJsonPrimitive }?.asString

/** Reads the whole body, or returns null if it is longer than [maxBytes]. */
private fun Response.readAtMost(maxBytes: Int): ByteArray? {
    val source = body.source()
    if (source.request(maxBytes + 1L)) return null
    return source.readByteArray()
}

/** Runs the call without blocking, reads the response off the main thread, and cancels with the coroutine. */
private suspend fun <T> OkHttpClient.execute(request: Request, read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) =
                continuation.resumeWith(runCatching { response.use(read) })
        })
    }
