package com.bitchat.android.miniapps

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An app that we have and can share. */
data class LibraryApp(
    val hashHex: String,
    val manifest: MiniAppManifest,
    /** Where it stands if it comes with BitChat, or null. */
    val shelf: MiniAppShelf? = null,
    /** What an app that comes with BitChat is called, by language. */
    private val names: Map<String, String> = emptyMap(),
    private val descriptions: Map<String, String> = emptyMap()
) {
    val isBuiltIn: Boolean get() = shelf != null

    /** For someone who has set the language [tag], such as `pt-BR`. */
    fun name(tag: String): String = names[MiniAppKit.languageFor(tag, names.keys)] ?: manifest.name

    fun description(tag: String): String =
        descriptions[MiniAppKit.languageFor(tag, descriptions.keys)] ?: manifest.description
}

/** The apps that come with BitChat, those we added and those we got from others. */
class MiniAppLibrary(
    /** Reads a file that comes with BitChat, from [ASSETS]. */
    shipped: (file: String) -> ByteArray?,
    private val files: MiniAppFiles,
    /** Copies of apps that came with BitChat and were opened. */
    private val opened: MiniAppFiles
) {
    private val kit = MiniAppKit(shipped)
    private val builtIn = ConcurrentHashMap<String, String>()
    private val _apps = MutableStateFlow<List<LibraryApp>>(emptyList())
    val apps: StateFlow<List<LibraryApp>> = _apps.asStateFlow()

    private var isLoaded = false

    /** Returns false if the key store did not answer for some apps. Then it has to be called again. */
    @Synchronized
    fun load(): Boolean {
        if (isLoaded) return true
        isLoaded = true
        val builtInApps = MiniAppShelf.entries.flatMap { shelf ->
            shelf.files.mapNotNull { name ->
                val composed = kit.compose(name) ?: return@mapNotNull null
                val app = MiniAppPackage.ofHtml(composed.content) ?: return@mapNotNull null
                builtIn[app.hashHex] = name
                LibraryApp(app.hashHex, app.manifest, shelf, composed.names, composed.descriptions)
            }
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
        builtIn[hashHex]?.let { return kit.compose(it)?.content }
        val from = if (_apps.value.any { it.hashHex == hashHex }) files else opened
        return from.load(hashHex)?.takeIf { it.isNotEmpty() && MiniAppPackage.ofHtml(it, FALLBACK_NAME)?.hashHex == hashHex }
    }

    /**
     * Keeps an app that comes with BitChat as it is now, because someone opened it: the next version of
     * BitChat may bring another one, and a game that has begun needs the one it began with.
     */
    @Synchronized
    fun keepOpened(hashHex: String, content: ByteArray) {
        if (!builtIn.containsKey(hashHex)) return
        val kept = opened.names()
        if (hashHex in kept) return
        // Those that BitChat still has are the least of a loss.
        (kept.filter(builtIn::containsKey) + kept.filterNot(builtIn::containsKey))
            .take((kept.size - MAX_OPENED + 1).coerceAtLeast(0)).forEach(opened::delete)
        opened.save(hashHex, content)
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
        opened.names().forEach(opened::delete)
        _apps.value = _apps.value.filter { it.isBuiltIn }
    }

    companion object {
        const val ASSETS = "mini_apps"
        private const val MAX_ADDED = 60
        private const val MAX_OPENED = 16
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
