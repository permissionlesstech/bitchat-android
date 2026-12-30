package com.bitchat.android.features.media.remote

import com.bitchat.android.features.media.remote.RemoteMediaException.Reason
import com.bitchat.android.nostr.protocol.NostrEvent
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
class BlossomClientTest {
    private val blob = ByteArray(40_000) { it.toByte() }
    private val hash = "ab".repeat(32)
    private lateinit var first: MockWebServer
    private lateinit var second: MockWebServer

    @Before
    fun setUp() {
        first = MockWebServer().also { it.start() }
        second = MockWebServer().also { it.start() }
    }

    @After
    fun tearDown() {
        first.close()
        second.close()
    }

    @Test
    fun `upload sends the opaque blob with a signed single use authorization`(): Unit = runBlocking {
        first.enqueue(uploaded())
        val progress = CopyOnWriteArrayList<Long>()

        val url = client().upload(blob, hash) { progress += it }

        assertEquals(storedUrl, url)
        assertEquals(blob.size.toLong(), progress.last())
        assertEquals(progress.sorted(), progress)

        val request = first.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/upload", request.url.encodedPath)
        assertEquals("application/octet-stream", request.headers["Content-Type"])
        assertArrayEquals(blob, request.body!!.toByteArray())

        val event = authorizationEvent(request.headers["Authorization"])
        assertTrue(event.isValidSignature())
        assertEquals(24242, event.kind)
        val tags = event.tags.associate { it[0] to it[1] }
        assertEquals("upload", tags["t"])
        assertEquals(hash, tags["x"])
        assertTrue(tags.getValue("expiration").toLong() > System.currentTimeMillis() / 1000)
    }

    @Test
    fun `failed upload moves on to the next server with a new identity`(): Unit = runBlocking {
        first.enqueue(MockResponse.Builder().code(500).build())
        second.enqueue(uploaded())
        second.enqueue(uploaded())
        val client = client()

        assertEquals(storedUrl, client.upload(blob, hash) {})
        assertNotEquals(
            authorizationEvent(first.takeRequest().headers["Authorization"]).pubkey,
            authorizationEvent(second.takeRequest().headers["Authorization"]).pubkey
        )

        // The server that worked is now tried first.
        client.upload(blob, hash) {}
        assertEquals(1, first.requestCount)
        assertEquals(2, second.requestCount)
    }

    @Test
    fun `unusable upload responses are failures`() {
        val responses = listOf(
            MockResponse.Builder().body("not json").build(),
            MockResponse.Builder().body("{}").build(),
            MockResponse.Builder().body("""{"url":"refused"}""").build(),
            MockResponse.Builder()
                .body("""{"url":"$storedUrl","sha256":"${"00".repeat(32)}"}""").build(),
            MockResponse.Builder().body("x".repeat(64 * 1024 + 1)).build(),
            MockResponse.Builder().code(307).addHeader("Location", second.url("/upload")).build()
        )
        responses.forEach { response ->
            first.enqueue(response)
            val error = assertThrows(RemoteMediaException::class.java) {
                runBlocking { client(listOf(first)).upload(blob, hash) {} }
            }
            assertEquals(Reason.SERVER_UNREACHABLE, error.reason)
        }
        assertEquals(0, second.requestCount)
    }

    @Test
    fun `download carries no identity and follows validated redirects`(): Unit = runBlocking {
        first.enqueue(redirectTo(second.url("/cdn").toString()))
        second.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())

        val bytes = client().download(first.url("/file").toString(), blob.size)

        assertArrayEquals(blob, bytes)
        assertNull(first.takeRequest().headers["Authorization"])
        assertNull(second.takeRequest().headers["Authorization"])
    }

    @Test
    fun `redirect to a refused address is not followed`() {
        first.enqueue(redirectTo("http://refused.example/file"))

        assertEquals(Reason.FAILED_SAFETY_CHECK, downloadFailure(first.url("/file").toString()))
    }

    @Test
    fun `redirect loop ends`() {
        repeat(4) { first.enqueue(redirectTo(first.url("/file").toString())) }

        assertEquals(Reason.SERVER_UNREACHABLE, downloadFailure(first.url("/file").toString()))
        assertEquals(4, first.requestCount)
    }

    @Test
    fun `download longer than announced is refused`() {
        first.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())
        first.enqueue(MockResponse.Builder().chunkedBody(Buffer().write(blob), 1024).build())

        repeat(2) {
            assertEquals(
                Reason.FAILED_SAFETY_CHECK,
                downloadFailure(first.url("/file").toString(), blob.size - 1)
            )
        }
    }

    @Test
    fun `expired file is distinguished from a broken server`() {
        first.enqueue(MockResponse.Builder().code(404).build())
        first.enqueue(MockResponse.Builder().code(503).build())

        assertEquals(Reason.NO_LONGER_AVAILABLE, downloadFailure(first.url("/file").toString()))
        assertEquals(Reason.SERVER_UNREACHABLE, downloadFailure(first.url("/file").toString()))
    }

    @Test
    fun `nothing is requested while Tor is selected but not connected`() {
        val offline = client(awaitRoute = { false })

        val upload = assertThrows(RemoteMediaException::class.java) {
            runBlocking { offline.upload(blob, hash) {} }
        }
        val download = assertThrows(RemoteMediaException::class.java) {
            runBlocking { offline.download(first.url("/file").toString(), blob.size) }
        }
        assertEquals(Reason.TOR_NOT_READY, upload.reason)
        assertEquals(Reason.TOR_NOT_READY, download.reason)
        assertEquals(0, first.requestCount)
    }

    private val storedUrl = "https://media.example.com/stored"

    private fun uploaded() =
        MockResponse.Builder().body("""{"url":"$storedUrl","sha256":"$hash"}""").build()

    private fun redirectTo(location: String) =
        MockResponse.Builder().code(302).addHeader("Location", location).build()

    private fun client(
        servers: List<MockWebServer> = listOf(first, second),
        awaitRoute: suspend () -> Boolean = { true }
    ) = BlossomClient(
        servers = servers.map { it.url("/").toString().removeSuffix("/") },
        sharedHttpClient = { OkHttpClient() },
        awaitRoute = awaitRoute,
        validateUrl = { url -> url.toHttpUrlOrNull()?.takeIf { "refused" !in it.host } },
        dns = Dns.SYSTEM
    )

    private fun downloadFailure(url: String, maxBytes: Int = blob.size): Reason =
        assertThrows(RemoteMediaException::class.java) {
            runBlocking { client().download(url, maxBytes) }
        }.reason

    private fun authorizationEvent(header: String?): NostrEvent {
        val json = String(Base64.getDecoder().decode(header!!.removePrefix("Nostr ")))
        return requireNotNull(NostrEvent.fromJsonString(json))
    }
}
