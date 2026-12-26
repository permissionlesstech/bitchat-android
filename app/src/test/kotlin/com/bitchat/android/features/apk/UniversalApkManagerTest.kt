package com.bitchat.android.features.apk

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.OkHttpProvider
import com.bitchat.android.net.TorMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Downloading, resuming, verifying and caching the shareable APK, against canned HTTP answers.
 * No request leaves the process: every call is answered by an interceptor.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class UniversalApkManagerTest {

    private val requests = mutableListOf<Request>()
    private val answers = ArrayDeque<(Request) -> Response>()
    private val packageManager = mock<PackageManager>()
    private var archive: PackageInfo? = null
    private lateinit var context: Context
    private lateinit var cache: File
    private var torModeBefore: Any? = null

    private val source = ApkDownloadSource(
        id = "mirror-one",
        displayName = "Mirror One",
        latestApkUrls = listOf(PRIMARY_URL, FALLBACK_URL)
    )
    private val secondSource = ApkDownloadSource(
        id = "mirror-two",
        displayName = "Mirror Two",
        latestApkUrls = listOf(SECOND_SOURCE_URL)
    )

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        val installedApk = File(app.cacheDir, "installed.apk").apply { delete() }
        context = object : ContextWrapper(app) {
            override fun getPackageManager(): PackageManager = this@UniversalApkManagerTest.packageManager
            override fun getApplicationContext(): Context = this
            override fun getApplicationInfo(): ApplicationInfo =
                ApplicationInfo(app.applicationInfo).apply {
                    sourceDir = installedApk.path
                    splitSourceDirs = null
                }
        }
        cache = File(app.cacheDir, "universal_apk")
        cache.deleteRecursively()
        app.getSharedPreferences("apk_network_cooldowns", Context.MODE_PRIVATE).edit().clear().commit()

        archive = packageInfo(OWN_CERTIFICATE, version = "9.9.9")
        val installed = packageInfo(OWN_CERTIFICATE, version = "1.0.0")
        whenever(packageManager.getPackageInfo(anyString(), anyInt())).thenReturn(installed)
        whenever(packageManager.getPackageArchiveInfo(anyString(), anyInt())).thenAnswer { archive }

        clientRef().set(
            OkHttpProvider.RoutedClient(
                OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
                    requests += chain.request()
                    answers.removeFirst()(chain.request())
                }).build(),
                OkHttpProvider.Route.DIRECT
            )
        )
        // The selected route is direct, so nothing waits for Tor.
        torModeBefore = torMode.get(ArtiTorManager.getInstance())
        torMode.set(ArtiTorManager.getInstance(), TorMode.OFF)
    }

    @After
    fun tearDown() {
        torMode.set(ArtiTorManager.getInstance(), torModeBefore)
        OkHttpProvider.reset()
        cache.deleteRecursively()
    }

    @Test
    fun `a full download is verified, stored under its version and described`() {
        val apk = apkBytes()
        answers += ok(apk, etag = "\"v1\"")
        val progress = mutableListOf<Int>()
        val phases = mutableListOf<ApkDownloader.DownloadPhase>()

        val file = download(progress = progress, phases = phases).getOrThrow()

        assertEquals("bitchat-universal-9.9.9.apk", file.name)
        assertArrayEquals(apk, file.readBytes())
        assertEquals(100, progress.last())
        assertEquals(
            listOf(
                ApkDownloader.DownloadPhase.AwaitingNetworkRoute,
                ApkDownloader.DownloadPhase.SelectingSource,
                ApkDownloader.DownloadPhase.Transferring,
                ApkDownloader.DownloadPhase.VerifyingSignature
            ),
            phases
        )
        val info = manager().getCachedApkInfo()!!
        assertEquals("9.9.9", info.version)
        assertEquals(UniversalApkManager.ApkSource.DOWNLOADED, info.source)
        assertEquals(ShareableApkVariant.UNIVERSAL, info.variant)
        assertEquals("mirror-one", info.downloadSourceId)
        assertNull("nothing is left to resume", manager().getPartialDownloadProgress())
    }

    @Test
    fun `an interrupted download resumes with a validated range and is stitched together`() {
        val apk = apkBytes()
        val half = apk.size / 2
        writePartial(apk.copyOf(half), expectedSize = apk.size.toLong(), validator = "\"v1\"")
        assertEquals(half * 100 / apk.size, manager().getPartialDownloadProgress())
        answers += partial(apk, start = half)

        val file = download().getOrThrow()

        assertEquals("bytes=$half-", requests.single().header("Range"))
        assertEquals("\"v1\"", requests.single().header("If-Range"))
        assertArrayEquals(apk, file.readBytes())
    }

    @Test
    fun `a full answer to a range request replaces the old bytes`() {
        val apk = apkBytes()
        writePartial(ByteArray(64) { 7 }, expectedSize = 4_096, validator = "\"old\"")
        answers += ok(apk, etag = "\"new\"")

        assertArrayEquals(apk, download().getOrThrow().readBytes())
    }

    @Test
    fun `a range that starts elsewhere is rejected and the partial is discarded`() {
        val apk = apkBytes()
        writePartial(apk.copyOf(100), expectedSize = apk.size.toLong(), validator = "\"v1\"")
        answers += partial(apk, start = 50)

        val failure = download().exceptionOrNull() as ApkDownloadException

        assertEquals(ApkDownloadFailureReason.InvalidResume, failure.reason)
        assertNoPartial()
    }

    @Test
    fun `partial bytes without a validator are never resumed`() {
        val apk = apkBytes()
        writePartial(apk.copyOf(100), expectedSize = apk.size.toLong(), validator = null)
        answers += ok(apk)

        download().getOrThrow()

        assertNull(requests.single().header("Range"))
    }

    @Test
    fun `416 completes a finished partial of unknown size and rejects any other`() {
        val apk = apkBytes()
        writePartial(apk, expectedSize = 0, validator = "\"v1\"")
        answers += { response(it, 416).header("Content-Range", "bytes */${apk.size}").build() }
        assertArrayEquals(apk, download().getOrThrow().readBytes())

        writePartial(apk.copyOf(100), expectedSize = 0, validator = "\"v1\"")
        answers += { response(it, 416).header("Content-Range", "bytes */${apk.size}").build() }
        val failure = download().exceptionOrNull() as ApkDownloadException
        assertEquals(ApkDownloadFailureReason.ResumeRejected, failure.reason)
        assertNoPartial()
    }

    @Test
    fun `a short body is incomplete and keeps what arrived for the next attempt`() {
        val apk = apkBytes()
        val start = 100
        writePartial(apk.copyOf(start), expectedSize = apk.size.toLong(), validator = "\"v1\"")
        answers += {
            response(it, 206)
                .header("Content-Range", "bytes $start-${apk.size - 1}/${apk.size}")
                .body(unsized(apk.copyOfRange(start, start + 50)))
                .build()
        }

        val failure = download().exceptionOrNull() as ApkDownloadException

        assertEquals(ApkDownloadFailureReason.Incomplete, failure.reason)
        assertTrue(failure.retryable)
        assertEquals(150L, File(cache, "download_temp.apk").length())
    }

    @Test
    fun `a missing asset falls back to the source's other file name`() {
        answers += { response(it, 404).build() }
        answers += ok(apkBytes())

        download().getOrThrow()

        assertEquals(listOf(PRIMARY_URL, FALLBACK_URL), requests.map { it.url.toString() })
    }

    @Test
    fun `a failing source hands over to the next one`() {
        answers += { response(it, 503).build() }
        answers += ok(apkBytes())

        download(sources = listOf(source, secondSource)).getOrThrow()

        assertEquals(listOf(PRIMARY_URL, SECOND_SOURCE_URL), requests.map { it.url.toString() })
        assertEquals("mirror-two", manager().getCachedApkInfo()!!.downloadSourceId)
    }

    @Test
    fun `a rate limit is remembered and blocks the next request`() {
        answers += { response(it, 429).header("Retry-After", "120").build() }

        val first = download().exceptionOrNull() as ApkDownloadException
        val second = download().exceptionOrNull() as ApkDownloadException

        assertEquals(ApkDownloadFailureReason.RateLimited, first.reason)
        assertEquals(ApkDownloadFailureReason.RateLimited, second.reason)
        assertEquals("the second attempt stays offline", 1, requests.size)
    }

    @Test
    fun `an APK signed by an unknown key is refused and erased`() {
        archive = packageInfo(OTHER_CERTIFICATE, version = "9.9.9")
        answers += ok(apkBytes(), etag = "\"v1\"")

        val failure = download().exceptionOrNull() as ApkDownloadException

        assertEquals(ApkDownloadFailureReason.UntrustedKey, failure.reason)
        assertFalse(failure.retryable)
        assertNoPartial()
        assertNull(manager().getCachedApkInfo())
    }

    @Test
    fun `an architecture-specific or foreign APK is refused and erased`() {
        answers += ok(apkBytes("lib/arm64-v8a/libone.so"))
        assertEquals(
            ApkDownloadFailureReason.NotUniversal,
            (download().exceptionOrNull() as ApkDownloadException).reason
        )
        assertNoPartial()

        archive = packageInfo(OWN_CERTIFICATE, version = "9.9.9", packageName = "org.example.other")
        answers += ok(apkBytes())
        assertEquals(
            ApkDownloadFailureReason.NotBitchat,
            (download().exceptionOrNull() as ApkDownloadException).reason
        )
        assertNoPartial()
    }

    @Test
    fun `a new download replaces the old file and deleting clears the slot`() {
        answers += ok(apkBytes())
        val old = download().getOrThrow()
        archive = packageInfo(OWN_CERTIFICATE, version = "10.0.0")
        answers += ok(apkBytes())
        val new = download().getOrThrow()

        assertFalse(old.exists())
        assertTrue(new.exists())
        assertTrue(manager().deleteCachedApk())
        assertFalse(new.exists())
        assertNull(manager().getCachedApkInfo())
        assertFalse(manager().deleteCachedApk())
    }

    @Test
    fun `the running standalone APK is shared unless a newer one is cached`() {
        File(context.applicationInfo.sourceDir).writeBytes(apkBytes("lib/arm64-v8a/libone.so"))

        val installed = runBlocking { manager().prepareLocalApkInfo() }!!
        assertEquals("1.0.0", installed.version)
        assertEquals(UniversalApkManager.ApkSource.INSTALLED, installed.source)
        assertEquals(ShareableApkVariant.ARM64, installed.variant)
        assertEquals("bitchat-universal-1.0.0-arm64-v8a.apk", installed.file.name)

        answers += ok(apkBytes())
        download().getOrThrow()
        assertEquals("9.9.9", runBlocking { manager().prepareLocalApkInfo() }!!.version)
    }

    private fun manager(sources: List<ApkDownloadSource> = listOf(source)) =
        UniversalApkManager(context, sources)

    private fun download(
        sources: List<ApkDownloadSource> = listOf(source),
        progress: MutableList<Int> = mutableListOf(),
        phases: MutableList<ApkDownloader.DownloadPhase> = mutableListOf()
    ): Result<File> = runBlocking {
        manager(sources).downloadUniversalApk({ progress += it }, { phases += it })
    }

    private fun writePartial(bytes: ByteArray, expectedSize: Long, validator: String?) {
        cache.mkdirs()
        File(cache, "download_temp.apk").writeBytes(bytes)
        val escaped = validator?.replace("\"", "\\\"")
        File(cache, "download_progress.json").writeText(
            """{"sourceId":"mirror-one","endpointUrl":"$PRIMARY_URL","expectedSize":$expectedSize""" +
                (escaped?.let { ""","validator":"$it"""" } ?: "") + "}"
        )
    }

    private fun assertNoPartial() {
        assertFalse(File(cache, "download_temp.apk").exists())
        assertFalse(File(cache, "download_progress.json").exists())
    }

    private fun ok(body: ByteArray, etag: String? = null): (Request) -> Response = { request ->
        response(request, 200).body(body.toResponseBody()).apply {
            etag?.let { header("ETag", it) }
        }.build()
    }

    private fun partial(apk: ByteArray, start: Int): (Request) -> Response = { request ->
        response(request, 206)
            .header("Content-Range", "bytes $start-${apk.size - 1}/${apk.size}")
            .body(apk.copyOfRange(start, apk.size).toResponseBody())
            .build()
    }

    private fun unsized(bytes: ByteArray) = object : okhttp3.ResponseBody() {
        override fun contentType() = null
        override fun contentLength() = -1L
        override fun source() = okio.Buffer().write(bytes)
    }

    private fun response(request: Request, code: Int) = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("canned")
        .body(ByteArray(0).toResponseBody())

    private fun apkBytes(vararg entries: String = arrayOf("classes.dex")): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(ByteArray(2_048) { (it * 31).toByte() })
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun packageInfo(
        certificate: ByteArray,
        version: String,
        packageName: String = context.packageName
    ): PackageInfo {
        val signing = mock<SigningInfo>()
        whenever(signing.hasMultipleSigners()).thenReturn(false)
        whenever(signing.signingCertificateHistory).thenReturn(arrayOf(Signature(certificate)))
        return PackageInfo().apply {
            this.packageName = packageName
            versionName = version
            signingInfo = signing
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun clientRef(): AtomicReference<OkHttpProvider.RoutedClient?> =
        OkHttpProvider::class.java.getDeclaredField("httpClientRef")
            .apply { isAccessible = true }
            .get(OkHttpProvider) as AtomicReference<OkHttpProvider.RoutedClient?>

    private val torMode =
        ArtiTorManager::class.java.getDeclaredField("desiredMode").apply { isAccessible = true }

    private companion object {
        const val PRIMARY_URL = "https://mirror-one.example/bitchat-universal.apk"
        const val FALLBACK_URL = "https://mirror-one.example/app-universal.apk"
        const val SECOND_SOURCE_URL = "https://mirror-two.example/bitchat-universal.apk"
        val OWN_CERTIFICATE = byteArrayOf(1, 2, 3)
        val OTHER_CERTIFICATE = byteArrayOf(9, 9, 9)
    }
}
