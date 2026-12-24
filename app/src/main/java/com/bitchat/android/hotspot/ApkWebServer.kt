package com.bitchat.android.hotspot

import android.content.Context
import android.text.TextUtils
import android.util.Log
import androidx.annotation.StringRes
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
            uri == "/bitchat.apk" -> {
                serveApk(language)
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

    /**
     * Generate HTML landing page in one of our languages.
     */
    private fun generateLandingPageHtml(language: String): String {
        val localized = languages.localizedContext(language)
        fun text(@StringRes id: Int, vararg arguments: Any) =
            TextUtils.htmlEncode(localized.getString(id, *arguments))

        val direction = if (HotspotPageLanguages.isRightToLeft(language)) "rtl" else "ltr"
        val version = appVersion?.let(TextUtils::htmlEncode) ?: text(R.string.hotspot_page_version_unknown)
        val apkSizeMb = apkFile.length() / 1024 / 1024

        return """
<!DOCTYPE html>
<html lang="$language" dir="$direction">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0, user-scalable=no">
    <title>${text(R.string.hotspot_page_download)}</title>
    <style>
        * {
            margin: 0;
            padding: 0;
            box-sizing: border-box;
        }

        body {
            font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Arial, sans-serif;
            background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
            min-height: 100vh;
            display: flex;
            align-items: center;
            justify-content: center;
            padding: 20px;
            color: #333;
        }

        .container {
            background: white;
            border-radius: 20px;
            padding: 40px 30px;
            max-width: 500px;
            width: 100%;
            box-shadow: 0 20px 60px rgba(0, 0, 0, 0.3);
            text-align: center;
        }

        .logo {
            font-size: 64px;
            margin-bottom: 20px;
        }

        h1 {
            font-size: 32px;
            margin-bottom: 10px;
            color: #667eea;
        }

        .subtitle {
            font-size: 16px;
            color: #666;
            margin-bottom: 30px;
        }

        .info-grid {
            display: grid;
            grid-template-columns: 1fr 1fr;
            gap: 15px;
            margin-bottom: 30px;
        }

        .info-box {
            background: #f5f7fa;
            padding: 15px;
            border-radius: 10px;
        }

        .info-label {
            font-size: 12px;
            color: #888;
            text-transform: uppercase;
            font-weight: 600;
            margin-bottom: 5px;
        }

        /* Many phones have no font with Georgian capitals. */
        :lang(ka) .info-label {
            text-transform: none;
        }

        .info-value {
            font-size: 18px;
            font-weight: bold;
            color: #333;
        }

        .download-button {
            display: inline-block;
            background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
            color: white;
            padding: 18px 40px;
            border-radius: 50px;
            text-decoration: none;
            font-size: 18px;
            font-weight: 600;
            margin-bottom: 30px;
            transition: transform 0.2s, box-shadow 0.2s;
            box-shadow: 0 4px 15px rgba(102, 126, 234, 0.4);
        }

        .download-button:hover {
            transform: translateY(-2px);
            box-shadow: 0 6px 20px rgba(102, 126, 234, 0.5);
        }

        .download-button:active {
            transform: translateY(0);
        }

        .instructions {
            text-align: start;
            background: #f5f7fa;
            padding: 20px;
            border-radius: 10px;
            margin-top: 20px;
        }

        .instructions h3 {
            font-size: 16px;
            margin-bottom: 15px;
            color: #667eea;
        }

        .instructions ol {
            margin-left: 20px;
        }

        [dir="rtl"] .instructions ol {
            margin-left: 0;
            margin-right: 20px;
        }

        .instructions li {
            margin-bottom: 10px;
            line-height: 1.6;
            font-size: 14px;
            color: #555;
        }

        .warning {
            background: #fff3cd;
            border: 1px solid #ffc107;
            padding: 15px;
            border-radius: 10px;
            margin-top: 20px;
            font-size: 13px;
            color: #856404;
            text-align: start;
        }

        .warning strong {
            display: block;
            margin-bottom: 5px;
        }
    </style>
</head>
<body>
    <div class="container">
        <div class="logo">🔒</div>
        <h1>bitchat</h1>
        <p class="subtitle">${text(R.string.hotspot_page_subtitle)}</p>

        <div class="info-grid">
            <div class="info-box">
                <div class="info-label">${text(R.string.hotspot_page_version)}</div>
                <div class="info-value"><bdi>$version</bdi></div>
            </div>
            <div class="info-box">
                <div class="info-label">${text(R.string.hotspot_page_size)}</div>
                <div class="info-value"><bdi>${text(R.string.hotspot_page_size_mb, apkSizeMb)}</bdi></div>
            </div>
        </div>

        <a href="/bitchat.apk" class="download-button">
            📥 ${text(R.string.hotspot_page_download)}
        </a>

        <div class="instructions">
            <h3>📱 ${text(R.string.hotspot_page_steps_title)}</h3>
            <ol>
                <li>${text(R.string.hotspot_page_step_1)}</li>
                <li>${text(R.string.hotspot_page_step_2)}</li>
                <li>${text(R.string.hotspot_page_step_3)}</li>
                <li>${text(R.string.hotspot_page_step_4)}</li>
                <li>${text(R.string.hotspot_page_step_5)}</li>
            </ol>
        </div>

        <div class="warning">
            <strong>⚠️ ${text(R.string.hotspot_page_note_title)}</strong>
            ${text(R.string.hotspot_page_note_body)}
        </div>
    </div>
</body>
</html>
        """.trimIndent()
    }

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
