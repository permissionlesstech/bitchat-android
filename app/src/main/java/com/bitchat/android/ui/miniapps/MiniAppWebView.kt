package com.bitchat.android.ui.miniapps

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.bitchat.android.miniapps.MiniAppLibrary
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Runs one mini app, cut off from everything but its session.
 *
 * The page is whatever someone in the chat has sent, so nothing here trusts it. It has no network
 * ([MiniAppSandbox]), no storage, no files, no permissions, no dialogs and no other pages, and its only
 * way out is the JSON it hands to [onMessage]. What that can do is decided by `MiniAppBridge`.
 */
// MiniAppSandbox.isSupported is checked before an app is opened at all.
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled", "RequiresFeature")
internal class MiniAppWebView(
    context: Context,
    private val content: ByteArray,
    /** `bitchat.js`. */
    script: String,
    background: Int,
    private val onMessage: (json: String) -> Unit,
    /** The engine died, or was killed for its memory. This view is of no more use. */
    private val onStopped: () -> Unit
) : WebView(context) {
    private var port: JavaScriptReplyProxy? = null

    init {
        settings.apply {
            javaScriptEnabled = true
            blockNetworkLoads = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            setSupportZoom(false)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            // There is no address to check, and checking would tell someone.
            safeBrowsingEnabled = false
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false)
        }
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        overScrollMode = View.OVER_SCROLL_NEVER
        setBackgroundColor(background)
        webViewClient = Client()
        webChromeClient = Chrome
        val anywhere = setOf("*")
        WebViewCompat.addWebMessageListener(this, PORT_NAME, anywhere, ::onPageMessage)
        // In every frame, before any script of the page.
        WebViewCompat.addDocumentStartJavaScript(this, script, anywhere)
    }

    /**
     * Lets the page run or stops it, timers included. Those stop for all pages of the process, but
     * there are no others, and the next one starts them again.
     */
    fun setOnScreen(isOnScreen: Boolean) {
        if (isOnScreen) {
            onResume()
            resumeTimers()
        } else {
            pauseTimers()
            onPause()
        }
    }

    /** Also for an app that does not ask whether it may be heard. */
    fun setSound(isOn: Boolean) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) WebViewCompat.setAudioMuted(this, !isOn)
    }

    fun start() = loadUrl(MiniAppSandbox.PAGE_URL)

    fun send(json: String) {
        port?.postMessage(json)
    }

    private fun onPageMessage(
        @Suppress("UNUSED_PARAMETER") view: WebView,
        message: WebMessageCompat,
        @Suppress("UNUSED_PARAMETER") sourceOrigin: Uri,
        isMainFrame: Boolean,
        replyProxy: JavaScriptReplyProxy
    ) {
        if (!isMainFrame) return
        port = replyProxy
        // Asking anything else for its text would throw.
        if (message.type == WebMessageCompat.TYPE_STRING) message.data?.let(onMessage)
    }

    private inner class Client : WebViewClient() {
        /** Answers everything itself, so nothing is left for the network. */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val isPage = MiniAppSandbox.isPage(request.url.toString(), request.isForMainFrame)
            return WebResourceResponse(
                if (isPage) "text/html" else "text/plain",
                "utf-8",
                if (isPage) 200 else 403,
                if (isPage) "OK" else "Forbidden",
                MiniAppSandbox.HEADERS,
                ByteArrayInputStream(if (isPage) content else ByteArray(0))
            )
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onStopped()
            return true
        }
    }

    /** Refuses whatever a page can ask for. */
    private object Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)

        override fun onShowFileChooser(
            view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
        ): Boolean {
            callback.onReceiveValue(null)
            return true
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message) = false

        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult) = refuse(result)

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult) = refuse(result)

        override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.confirm()
            return true
        }

        override fun onJsPrompt(
            view: WebView, url: String, message: String, default: String?, result: JsPromptResult
        ) = refuse(result)

        /** Not into the system log, where what is said in the chat has no place. */
        override fun onConsoleMessage(message: ConsoleMessage) = true

        private fun refuse(result: JsResult): Boolean {
            result.cancel()
            return true
        }
    }

    private companion object {
        /** `bitchat.js` takes this away before the page sees it. */
        const val PORT_NAME = "bitchatPort"
    }
}

/** What keeps a mini app away from the network. Several layers, as each alone has had holes. */
internal object MiniAppSandbox {
    /** `.invalid` is reserved and never resolves. */
    const val PAGE_URL = "https://app.bitchat.invalid/"

    /** Nothing listens on this port, and only the system could. */
    private const val DEAD_PROXY = "http://127.0.0.1:9"

    val HEADERS = mapOf(
        "Content-Security-Policy" to listOf(
            "default-src 'none'",
            "script-src 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval'",
            "style-src 'unsafe-inline'",
            "img-src data: blob:",
            "media-src data: blob:",
            "font-src data: blob:",
            "connect-src 'none'",
            "frame-src 'none'",
            "worker-src 'none'",
            "object-src 'none'",
            "form-action 'none'",
            "base-uri 'none'",
            "webrtc 'block'",
            "sandbox allow-scripts"
        ).joinToString("; "),
        "Permissions-Policy" to
            "camera=(), microphone=(), geolocation=(), display-capture=(), usb=(), serial=(), bluetooth=(), hid=()",
        "Referrer-Policy" to "no-referrer",
        "X-Content-Type-Options" to "nosniff",
        "X-DNS-Prefetch-Control" to "off",
        "Cache-Control" to "no-store"
    )

    /** Everything else that is asked for gets a 403. */
    fun isPage(url: String, isForMainFrame: Boolean) = isForMainFrame && url == PAGE_URL

    /** The BitChat side of every page. */
    suspend fun script(context: Context): String = withContext(Dispatchers.IO) {
        context.assets.open("${MiniAppLibrary.ASSETS}/bitchat.js").use { it.readBytes().decodeToString() }
    }

    /** Whether the installed engine can keep an app apart. Without that we open none. */
    val isSupported: Boolean
        get() = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        }.getOrDefault(false)

    /**
     * Sends whatever the engine might still try to load into the void. Holds for the whole process and
     * is never undone, as nothing else in BitChat shows web pages.
     */
    @SuppressLint("RequiresFeature") // isSupported has been checked.
    suspend fun cutOff() = suspendCancellableCoroutine { continuation ->
        val nowhere = ProxyConfig.Builder().addProxyRule(DEAD_PROXY).removeImplicitRules().build()
        ProxyController.getInstance().setProxyOverride(nowhere, Runnable::run) {
            if (continuation.isActive) continuation.resume(Unit)
        }
    }

    fun css(color: Int): String =
        "rgba(${Color.red(color)}, ${Color.green(color)}, ${Color.blue(color)}, ${Color.alpha(color) / 255f})"
}
