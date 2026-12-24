package com.bitchat.android.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.bitchat.android.R
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight HTTP server for serving the universal APK over Wi-Fi P2P hotspot.
 * Based on NanoHTTPD.
 */
class ApkWebServer(
    private val context: Context,
    private val apkFile: File,
    private val port: Int = DEFAULT_PORT
) : NanoHTTPD(port) {

    companion object {
        private const val TAG = "ApkWebServer"
        const val DEFAULT_PORT = 9999
        private const val APK_PATH = "/bitchat.apk"
        private const val FONT_PATH = "/geist-mono.ttf"
        private const val HTML = "text/html; charset=utf-8"
        private const val PLAIN_TEXT = "text/plain; charset=utf-8"
    }

    private val appVersion: String? by lazy {
        try {
            context.packageManager
                .getPackageArchiveInfo(apkFile.absolutePath, 0)
                ?.versionName
        } catch (e: Exception) {
            null
        }
    }

    private val languages = HotspotPageLanguages(context)

    // The landing page by language tag: generated once each, reused for all requests.
    // Requests arrive on a thread each.
    private val cachedHtml = ConcurrentHashMap<String, String>()

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"

        Log.d(TAG, "Request: ${session.method} $uri from ${session.remoteIpAddress}")

        val language = languages.choose(session.headers["accept-language"])

        return when {
            uri == APK_PATH -> {
                serveApk(language)
            }
            uri == FONT_PATH -> {
                serveFont()
            }
            uri == "/favicon.ico" -> {
                newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
            }
            else -> {
                serveLandingPage(language)
            }
        }
    }

    /**
     * Serve the APK file.
     */
    private fun serveApk(language: String): Response {
        return try {
            if (!apkFile.exists()) {
                Log.e(TAG, "APK file not found: ${apkFile.path}")
                return newFixedLengthResponse(
                    Response.Status.NOT_FOUND,
                    PLAIN_TEXT,
                    languages.localizedContext(language).getString(R.string.hotspot_page_apk_missing)
                )
            }

            Log.d(TAG, "Serving APK: ${apkFile.name} (${apkFile.length() / 1024 / 1024}MB)")

            val inputStream = FileInputStream(apkFile)
            val response = newFixedLengthResponse(
                Response.Status.OK,
                "application/vnd.android.package-archive",
                inputStream,
                apkFile.length()
            )

            response.addHeader("Content-Disposition", "attachment; filename=\"bitchat-${appVersion ?: "Unknown"}.apk\"")
            response.addHeader("Accept-Ranges", "bytes")

            response
        } catch (e: Exception) {
            Log.e(TAG, "Error serving APK", e)
            newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR,
                PLAIN_TEXT,
                languages.localizedContext(language).getString(R.string.prepare_apk_error_generic)
            )
        }
    }

    /**
     * Serve the HTML landing page.
     */
    private fun serveLandingPage(language: String): Response {
        return newFixedLengthResponse(
            Response.Status.OK,
            HTML,
            cachedHtml.getOrPut(language) { generateLandingPageHtml(language) }
        )
    }

    private fun generateLandingPageHtml(language: String): String = hotspotPageHtml(
        texts = languages.localizedContext(language),
        language = language,
        version = appVersion,
        apkSizeMb = apkFile.length() / 1024 / 1024,
        apkPath = APK_PATH,
        fontPath = FONT_PATH,
    )

    /**
     * Serve the font of the app's labels: the visitor has no internet to get it from.
     */
    @SuppressLint("ResourceType") // A font is a file like a raw resource, and opens the same way.
    private fun serveFont(): Response =
        newChunkedResponse(Response.Status.OK, "font/ttf", context.resources.openRawResource(R.font.geist_mono_medium))

    /**
     * Start the server.
     */
    fun startServer() {
        try {
            start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            Log.d(TAG, "Web server started on port $port")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start web server", e)
            throw e
        }
    }

    /**
     * Stop the server.
     */
    fun stopServer() {
        try {
            stop()
            Log.d(TAG, "Web server stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping web server", e)
        }
    }
}
