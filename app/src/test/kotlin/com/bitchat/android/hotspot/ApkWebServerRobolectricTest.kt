package com.bitchat.android.hotspot

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.text.TextUtils
import android.util.Xml
import com.bitchat.android.R
import com.bitchat.android.language.LanguagePreferenceManager
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/** What a visitor's browser gets, asked for over loopback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ApkWebServerRobolectricTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val app get() = TranslatedContext(RuntimeEnvironment.getApplication())
    private val apk by lazy { folder.newFile("app.apk").apply { writeBytes(ByteArray(3 * 1024 * 1024)) } }
    private var server: ApkWebServer? = null

    @After
    fun stop() {
        server?.stopServer()
    }

    @Test
    fun `every language of the app gets a complete page`() {
        start()
        val tags = LanguagePreferenceManager.readLanguageTags(app, R.xml.locales_config)
        assertEquals(TextFiles.directory.listFiles().orEmpty().count { File(it, "strings.xml").isFile }, tags.size + 1)

        (tags + "en").forEach { tag ->
            val texts = TextFiles.pageTexts(tag)
            assertEquals(tag, TextFiles.pageTexts("en").keys, texts.keys)

            val page = get(acceptLanguage = tag)

            assertTrue(tag, page.body.contains("<html lang=\"$tag\" "))
            (texts - "hotspot_page_apk_missing" - "hotspot_page_size_mb").forEach { (name, text) ->
                assertTrue("$tag $name", page.body.contains(TextUtils.htmlEncode(text)))
            }
            val unit = texts.getValue("hotspot_page_size_mb").substringAfter("%1\$d")
            assertTrue(tag, Regex("<bdi>\\p{Nd}$unit</bdi>").containsMatchIn(page.body))
        }
    }

    @Test
    fun `no language but English shows the English sentences`() {
        val english = TextFiles.pageTexts("en")
        val sentences = english.filterKeys { "step" in it || "note" in it || "offline" in it }

        LanguagePreferenceManager.readLanguageTags(app, R.xml.locales_config).forEach { tag ->
            val texts = TextFiles.pageTexts(tag)
            sentences.forEach { (name, text) -> assertFalse("$tag $name", texts[name] == text) }
        }
    }

    @Test
    fun `pages of several visitors at once don't mix`() {
        start()
        val tags = List(5) { listOf("de", "ar", "ja", "en", "zh-TW", "he") }.flatten()
        val visitors = Executors.newFixedThreadPool(8)
        try {
            val pages = visitors.invokeAll(tags.map { Callable { get(it).body } }, 30, TimeUnit.SECONDS)
            tags.zip(pages).forEach { (tag, page) ->
                assertTrue(tag, page.get().contains(TextUtils.htmlEncode(TextFiles.pageTexts(tag)["hotspot_page_note_body"])))
            }
        } finally {
            visitors.shutdownNow()
        }
    }

    @Test
    fun `Arabic runs right to left and English left to right`() {
        start()

        assertTrue(get("ar").body.contains("<html lang=\"ar\" dir=\"rtl\">"))
        assertTrue(get("en").body.contains("<html lang=\"en\" dir=\"ltr\">"))
    }

    @Test
    fun `the page is UTF-8 and says so`() {
        start()

        val page = get("ja")

        assertEquals("text/html; charset=utf-8", page.contentType)
        assertTrue(page.body.contains("bitchat をダウンロード"))
    }

    @Test
    fun `quotes in a text are escaped`() {
        start()

        assertTrue(get("bn").body.contains("&quot;ইনস্টল করুন&quot;"))
        assertTrue(get("fr").body.contains("Installation d&#39;applis inconnues"))
    }

    @Test
    fun `the page asks for nothing but the app and the font`() {
        start()

        val page = get("en").body
        val links = Regex("(?:href|src)=\"(.*?)\"|url\\(\"(.*?)\"\\)").findAll(page)
            .map { it.groupValues[1] + it.groupValues[2] }.toSet()

        assertEquals(setOf("/bitchat.apk", "/geist-mono.ttf"), links)
        assertFalse(page.contains("//"))
    }

    @Test
    fun `the font of the labels is served`() {
        start()

        val font = get("en", "/geist-mono.ttf")

        assertEquals("font/ttf", font.contentType)
        assertArrayEquals(TextFiles.font.readBytes(), font.bytes)
    }

    @Test
    fun `the version is shown when the app has one`() {
        start()
        assertFalse(get("en").body.contains("<span class=\"label version\">"))
        server!!.stopServer()

        shadowOf(app.packageManager).setPackageArchiveInfo(apk.absolutePath, PackageInfo().apply { versionName = "1.2.3" })
        start()

        assertTrue(get("ar").body.contains("<bdi>v1.2.3</bdi>"))
    }

    @Test
    fun `without a language we have the page is in the language of the app`() {
        RuntimeEnvironment.setQualifiers("fr")
        start()

        listOf(null, "is,da;q=0.5", "<script>", "x".repeat(4000)).forEach {
            assertTrue(it?.take(20), get(it).body.contains("<html lang=\"fr\" "))
        }
        assertTrue(get("de").body.contains("<html lang=\"de\" "))
    }

    @Test
    fun `without a language we have on either phone the page is English`() {
        RuntimeEnvironment.setQualifiers("is")
        start()

        assertTrue(get("da").body.contains("<html lang=\"en\" "))
    }

    @Test
    @Config(sdk = [31])
    fun `the language chosen in the app counts on Android 12 too`() {
        // Where AppCompat keeps the choice before Android 13.
        app.openFileOutput("androidx.appcompat.app.AppCompatDelegate.application_locales_record_file", 0).use {
            it.write("""<?xml version='1.0' encoding='UTF-8'?><locales application_locales="uk" />""".toByteArray())
        }
        start()

        assertTrue(get("is").body.contains("<html lang=\"uk\" "))
    }

    @Test
    fun `nothing of the header reaches the page`() {
        start()

        val body = get("de-x-visitor,\"><script>visitor</script>;q=0.5").body

        assertTrue(body.contains("<html lang=\"de\" dir=\"ltr\">"))
        assertFalse(body.contains("visitor"))
    }

    @Test
    fun `a language this phone has no texts for is not promised`() {
        // An install from Google Play may hold only the languages of the phone.
        start(TranslatedContext(app.baseContext, notInstalled = "ar"))

        assertTrue(get("ar").body.contains("<html lang=\"en\" dir=\"ltr\">"))
        assertTrue(get("ar,de;q=0.5").body.contains("<html lang=\"de\" "))
    }

    @Test
    fun `a missing app is reported in the visitor's language`() {
        apk.delete()
        start()

        val error = get("ru", "/bitchat.apk")

        assertEquals(HttpURLConnection.HTTP_NOT_FOUND, error.status)
        assertEquals("text/plain; charset=utf-8", error.contentType)
        assertEquals("Файл APK не найден", error.body)
    }

    @Test
    fun `an app that can't be read is reported without naming the file`() {
        start(apk = folder.newFolder("unreadable"))

        val error = get("de", "/bitchat.apk")

        assertEquals(HttpURLConnection.HTTP_INTERNAL_ERROR, error.status)
        assertEquals("text/plain; charset=utf-8", error.contentType)
        assertEquals("Download fehlgeschlagen. Bitte versuch es noch einmal.", error.body)
    }

    private fun start(context: Context = app, apk: File = this.apk) {
        server = ApkWebServer(context, apk, port = 0).apply { startServer() }
    }

    private class Answer(val status: Int, val contentType: String?, val bytes: ByteArray) {
        val body get() = bytes.toString(Charsets.UTF_8)
    }

    private fun get(acceptLanguage: String?, path: String = "/"): Answer {
        val connection = URL("http://127.0.0.1:${server!!.listeningPort}$path").openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        acceptLanguage?.let { connection.setRequestProperty("Accept-Language", it) }
        return try {
            val status = connection.responseCode
            val body = (if (status < 400) connection.inputStream else connection.errorStream).use { it.readBytes() }
            Answer(status, connection.contentType, body)
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * The app with its texts read from the source files: unit tests run without the app's resources.
 * That Android finds them too is checked by HotspotPageInstrumentedTest.
 */
private class TranslatedContext(
    base: Context,
    private val configuration: Configuration = base.resources.configuration,
    private val notInstalled: String? = null,
) : ContextWrapper(base) {
    private val texts by lazy {
        val tag = configuration.locales[0].toLanguageTag()
        TextFiles.texts(if (tag == notInstalled || !TextFiles.file(tag).isFile) "en" else tag)
    }

    @Suppress("DEPRECATION")
    private val translated = object : Resources(base.assets, base.resources.displayMetrics, configuration) {
        override fun getText(id: Int): CharSequence {
            val name = TextFiles.names.getValue(id)
            return texts[name] ?: TextFiles.texts("en").getValue(name)
        }

        override fun openRawResource(id: Int): InputStream {
            assertEquals(R.font.geist_mono_medium, id)
            return TextFiles.font.inputStream()
        }

        override fun getXml(id: Int): XmlResourceParser {
            assertEquals(R.xml.locales_config, id)
            val parser = Xml.newPullParser().apply {
                setInput(File(TextFiles.directory, "xml/locales_config.xml").reader())
            }
            return mock(XmlResourceParser::class.java) { call ->
                val method = call.method
                parser.javaClass.getMethod(method.name, *method.parameterTypes).invoke(parser, *call.arguments)
            }
        }
    }

    override fun getResources(): Resources = translated

    override fun createConfigurationContext(configuration: Configuration): Context =
        TranslatedContext(baseContext, configuration, notInstalled)
}

private object TextFiles {
    val directory = listOf(File("src/main/res"), File("app/src/main/res")).first(File::isDirectory)
    val font = File(directory, "../../../../core/designsystem/src/main/res/font/geist_mono_medium.ttf")
    val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }
    private val elsewhere = setOf("about_tagline", "about_footer", "version_prefix", "prepare_apk_error_generic")
    private val read = ConcurrentHashMap<String, Map<String, String>>()

    fun file(tag: String) =
        File(directory, (if (tag == "en") "values" else "values-" + tag.replace("-", "-r")) + "/strings.xml")

    /** Only the texts the server shows: this stays in memory while the other tests run. */
    fun texts(tag: String): Map<String, String> = read.getOrPut(tag) {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file(tag)).documentElement
        (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }
            .filter { it.getAttribute("name").startsWith("hotspot_page_") || it.getAttribute("name") in elsewhere }
            .associate { it.getAttribute("name") to it.textContent.replace("\\'", "'").replace("\\\"", "\"") }
    }

    fun pageTexts(tag: String) =
        texts(tag).filterKeys { it.startsWith("hotspot_page_") || it == "about_tagline" || it == "about_footer" }
}
