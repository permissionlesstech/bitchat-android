package com.bitchat.android.hotspot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.R
import com.bitchat.android.language.LanguagePreferenceManager
import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Unit tests run without the app's resources; this checks that Android finds each language's texts. */
class HotspotPageInstrumentedTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    /**
     * Android asks an app's resources for "iw" and "in", never for "he" and "id", so it doesn't find
     * the texts in values-he and values-id. Nothing in the app is shown in these two languages yet.
     */
    private val notFoundByAndroid = setOf("he", "id")

    @Test
    fun everyLanguageAndroidFindsGetsItsOwnPage() {
        val tags = LanguagePreferenceManager.readLanguageTags(context, R.xml.locales_config) + "en" - notFoundByAndroid

        assertEquals(tags.associateWith { it }, pages(tags).mapValues { (_, page) -> page.language() })
    }

    @Test
    fun textsAndroidDoesNotFindAreNotPromised() {
        pages(notFoundByAndroid.toList()).forEach { (tag, page) ->
            val isEnglish = page.contains("Download bitchat")
            assertEquals(tag, if (isEnglish) "en" else tag, page.language())
        }
    }

    @Test
    fun theVisitorsNextLanguageIsUsedInstead() {
        val header = "he-IL,he;q=0.9,ar;q=0.8"
        val page = pages(listOf(header)).getValue(header)

        assertTrue(page.language() in listOf("he", "ar"))
        assertTrue(page.contains("dir=\"rtl\""))
    }

    private fun String.language() = Regex("<html lang=\"(.*?)\"").find(this)?.groupValues?.get(1)

    private fun pages(acceptLanguages: List<String>): Map<String, String> {
        val server = ApkWebServer(context, folder.newFile(), port = 0).apply { startServer() }
        try {
            return acceptLanguages.associateWith { get(server.listeningPort, it) }
        } finally {
            server.stopServer()
        }
    }

    // A plain socket: Android 11 refuses HTTP without TLS to its own clients.
    private fun get(port: Int, acceptLanguage: String): String = Socket("127.0.0.1", port).use { socket ->
        socket.soTimeout = 10_000
        socket.getOutputStream().write(
            "GET / HTTP/1.1\r\nHost: localhost\r\nAccept-Language: $acceptLanguage\r\nConnection: close\r\n\r\n"
                .toByteArray()
        )
        socket.getInputStream().readBytes().toString(Charsets.UTF_8)
    }
}
