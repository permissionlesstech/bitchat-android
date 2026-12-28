package com.bitchat.android.miniapps

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An app that we have and can share. */
data class LibraryApp(
    val hashHex: String,
    val manifest: MiniAppManifest,
    /** Which of [MiniAppLibrary.BUILT_IN] this is, or null. */
    val shippedAs: String? = null
) {
    val isBuiltIn: Boolean get() = shippedAs != null
}

/** The apps that come with BitChat, those we added and those we got from others. */
class MiniAppLibrary(
    /** Reads one of [BUILT_IN]. */
    private val shipped: (name: String) -> ByteArray?,
    private val files: MiniAppFiles
) {
    private val builtIn = ConcurrentHashMap<String, String>()
    private val _apps = MutableStateFlow<List<LibraryApp>>(emptyList())
    val apps: StateFlow<List<LibraryApp>> = _apps.asStateFlow()

    private var isLoaded = false

    /** Returns false if the key store did not answer for some apps. Then it has to be called again. */
    @Synchronized
    fun load(): Boolean {
        if (isLoaded) return true
        isLoaded = true
        val builtInApps = BUILT_IN.mapNotNull { name ->
            val app = shipped(name)?.let { MiniAppPackage.ofHtml(it) } ?: return@mapNotNull null
            builtIn[app.hashHex] = name
            LibraryApp(app.hashHex, app.manifest, shippedAs = name)
        }
        val added = files.names().filter { !builtIn.containsKey(it) }.mapNotNull { hash ->
            val content = files.load(hash)
            if (content == null) {
                isLoaded = false
                return@mapNotNull null
            }
            val app = MiniAppPackage.ofHtml(content, FALLBACK_NAME)?.takeIf { it.hashHex == hash }
            if (app == null) files.delete(hash)
            app?.let { LibraryApp(hash, it.manifest) }
        }
        _apps.value = builtInApps + added.sortedBy { it.manifest.name.lowercase() }
        return isLoaded
    }

    fun content(hashHex: String): ByteArray? {
        builtIn[hashHex]?.let { return shipped(it) }
        if (_apps.value.none { it.hashHex == hashHex }) return null
        return files.load(hashHex)?.takeIf { it.isNotEmpty() }
    }

    fun find(hashHex: String): LibraryApp? = _apps.value.firstOrNull { it.hashHex == hashHex }

    /** Keeps [app]. Returns null if there is no room for it. */
    @Synchronized
    fun add(app: MiniAppPackage): LibraryApp? {
        find(app.hashHex)?.let { return it }
        if (_apps.value.count { !it.isBuiltIn } >= MAX_ADDED) return null
        if (!files.save(app.hashHex, app.content)) return null
        val added = LibraryApp(app.hashHex, app.manifest)
        _apps.value = _apps.value.filter { it.isBuiltIn } +
            (_apps.value.filterNot { it.isBuiltIn } + added).sortedBy { it.manifest.name.lowercase() }
        return added
    }

    @Synchronized
    fun remove(hashHex: String) {
        if (find(hashHex)?.isBuiltIn != false) return
        files.delete(hashHex)
        _apps.value = _apps.value.filterNot { it.hashHex == hashHex }
    }

    @Synchronized
    fun wipe() {
        // Those that could not be read as well.
        files.names().forEach(files::delete)
        _apps.value = _apps.value.filter { it.isBuiltIn }
    }

    companion object {
        const val ASSETS = "mini_apps"
        val BUILT_IN = listOf("chess.html", "four-in-a-row.html", "sea-battle.html", "doodle-wall.html")
        private const val MAX_ADDED = 60
        /** Only for a file without a title that was named after itself when it was added. */
        private const val FALLBACK_NAME = "App"

        private const val GAP = """\s*+(?:<!--[\s\S]*?-->\s*+)*+"""
        private val HEAD = Regex(
            """\uFEFF?$GAP(?:<!doctype\b[^>]*>)?$GAP(?:<html\b[^>]*>)?$GAP(?:<head\b[^>]*>)?""", RegexOption.IGNORE_CASE
        )

        /** Gives a file without a title one, where the head begins. */
        internal fun titled(content: ByteArray, name: String): ByteArray {
            val text = content.decodeToString()
            val escaped = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val at = HEAD.matchAt(text, 0)?.value?.length ?: 0
            return (text.substring(0, at) + "<title>$escaped</title>" + text.substring(at)).toByteArray()
        }
    }
}
