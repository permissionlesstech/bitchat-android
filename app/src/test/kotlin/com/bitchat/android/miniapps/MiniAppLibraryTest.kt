package com.bitchat.android.miniapps

import com.bitchat.android.model.MiniAppInvite
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MiniAppLibraryTest {
    private val files = MemoryFiles()
    private val opened = MemoryFiles()
    private val assets = listOf(File("src/main/assets/mini_apps"), File("app/src/main/assets/mini_apps")).first(File::isDirectory)
    private fun shipped(file: String) = File(assets, file).takeIf(File::exists)?.readBytes()
    private fun library(shipped: (String) -> ByteArray? = ::shipped) = MiniAppLibrary(shipped, files, opened).also { it.load() }
    private val note = requireNotNull(MiniAppPackage.ofHtml("<!doctype html><title>Notes</title>".toByteArray()))

    /** Text by text, with the languages in the first row. */
    private val table = File(assets, "texts.tsv").readLines().map { it.split('\t') }

    @Test
    fun `every app that comes with BitChat can be shared`() {
        val library = library()
        val apps = library.apps.value
        assertEquals(MiniAppShelf.entries.sumOf { it.files.size }, apps.size)
        assertEquals(apps.size, apps.map { it.manifest.name }.toSet().size)
        apps.forEach { app ->
            val content = requireNotNull(library.content(app.hashHex))
            assertTrue(app.manifest.icon.isNotEmpty() && app.manifest.description.isNotEmpty())
            val invite = requireNotNull(MiniAppPackage.ofHtml(content)).invite(ByteArray(16))
            assertEquals(invite, MiniAppInvite.parse(invite.encode()))
        }
    }

    @Test
    fun `every app file stands on one shelf`() {
        val shelved = MiniAppShelf.entries.flatMap { it.files }
        val shipped = assets.list().orEmpty().filter { it.endsWith(".html") }.map { it.removeSuffix(".html") }
        assertEquals(shipped.sorted(), shelved.sorted())
    }

    @Test
    fun `a shelf holds what its name says`() {
        val apps = library().apps.value
        apps.filter { it.shelf == MiniAppShelf.FOR_TWO }.forEach { assertEquals(it.manifest.name, 2, it.manifest.minPlayers) }
        apps.filter { it.shelf == MiniAppShelf.ALONE }.forEach { assertEquals(it.manifest.name, 1, it.manifest.minPlayers) }
        assertEquals(
            setOf("Odd one out", "Secret draw"),
            apps.filter { it.manifest.minPlayers > 2 }.map { it.manifest.name }.toSet()
        )
    }

    @Test
    fun `the apps that come with BitChat load nothing from elsewhere`() {
        val library = library()
        library.apps.value.forEach { app ->
            val html = requireNotNull(library.content(app.hashHex)).decodeToString()
            assertFalse(app.manifest.name, Regex("https?://|\\bsrc=|@import|url\\((?!#)").containsMatchIn(html))
            assertFalse(app.manifest.name, "<!--kit-->" in html || "/*texts*/" in html)
        }
    }

    @Test
    fun `the apps that come with BitChat have every text in every language of BitChat`() {
        val res = listOf(File("src/main/res"), File("app/src/main/res")).first(File::isDirectory)
        val languages = res.list().orEmpty().filter { it.startsWith("values-") && it != "values-night" }
            .map { it.removePrefix("values-").replace("-r", "-") }.toSet() - "zh-CN" + "en"
        assertEquals("en", table.first().first())
        assertEquals(languages, table.first().toSet())
        table.drop(1).forEach { row ->
            assertEquals(row.first(), table.first().size, row.size)
            assertTrue(row.first(), row.none { it.isBlank() || '|' in it })
            assertEquals(row.first(), setOf("{0}" in row.first()), row.map { "{0}" in it }.toSet())
        }
        val translated = table.drop(1).map { it.first() }.toSet()
        val used = assets.listFiles().orEmpty().filter { it.name.endsWith(".html") || it.name == "kit.js" }
            .flatMap { MiniAppKit.textsIn(it.readText()) } +
            library().apps.value.flatMap { listOf(it.manifest.name, it.manifest.description) }
        assertEquals(emptySet<String>(), used.toSet() - translated)
        assertEquals("not used any more", emptySet<String>(), translated - used.toSet())
    }

    @Test
    fun `an app that comes with BitChat is listed in the language of its reader`() {
        val chess = library().apps.value.first()
        assertEquals(listOf("Chess", "Schach", "Шахматы"), listOf("en-US", "de", "ru-RU").map(chess::name))
        assertEquals("Chess", chess.name("cy"))
        val languages = table.first().toSet()
        val read = mapOf("pt-BR" to "pt-BR", "pt-PT" to "pt", "pa-Arab-PK" to "pa-PK", "zh-Hant-HK" to "zh-TW", "zh-Hans-CN" to "zh")
        read.forEach { (tag, language) -> assertEquals(tag, language, MiniAppKit.languageFor(tag, languages)) }
    }

    @Test
    fun `an app opened before an update of BitChat can still be opened after it`() {
        val before = library()
        val chess = before.apps.value.first()
        val content = requireNotNull(before.content(chess.hashHex))
        before.keepOpened(chess.hashHex, content)
        val after = library { file -> shipped(file)?.let { if (file == "kit.css") it + "/**/".toByteArray() else it } }
        assertNull(after.find(chess.hashHex))
        assertArrayEquals(content, after.content(chess.hashHex))
    }

    @Test
    fun `only the last opened apps are kept`() {
        val library = library()
        library.apps.value.forEach { library.keepOpened(it.hashHex, requireNotNull(library.content(it.hashHex))) }
        assertEquals(16, opened.names().size)
        assertTrue(library.apps.value.last().hashHex in opened.names())
        library.keepOpened(note.hashHex, note.content)
        assertFalse(note.hashHex in opened.names())
    }

    @Test
    fun `an added app is there after a restart until it is removed`() {
        assertNotNull(library().add(note))
        val library = library()
        assertArrayEquals(note.content, library.content(note.hashHex))
        library.remove(note.hashHex)
        assertNull(library().find(note.hashHex))
    }

    @Test
    fun `an added app that cannot be read at first is there later`() {
        library().add(note)
        files.isLocked = true
        val library = MiniAppLibrary(::shipped, files, opened)
        assertFalse(library.load())
        assertNull(library.find(note.hashHex))
        files.isLocked = false
        assertTrue(library.load())
        assertNotNull(library.find(note.hashHex))
    }

    @Test
    fun `a file without a title gets one at the start of its head`() {
        val script = "<script>const page = '<head><html>'</script>"
        mapOf(
            "<!doctype html>\n<!-- a > b -->\n<html lang=en>\n<head>$script" to "<!doctype html>\n<!-- a > b -->\n<html lang=en>\n<head><title>A&amp;B</title>$script",
            "<!doctype html><header>x</header>$script" to "<!doctype html><title>A&amp;B</title><header>x</header>$script",
            "<p>x</p>$script" to "<title>A&amp;B</title><p>x</p>$script"
        ).forEach { (before, after) ->
            assertEquals(after, MiniAppLibrary.titled(before.toByteArray(), "A&B").decodeToString())
        }
    }

    @Test
    fun `a file whose content has changed is not opened under its old name`() {
        library().add(note)
        files.save(note.hashHex, "<!doctype html><title>Else</title>".toByteArray())
        assertNull(library().content(note.hashHex))
    }

    @Test
    fun `a wipe leaves only what comes with BitChat`() {
        val library = library()
        library.add(note)
        val chess = library.apps.value.first()
        library.keepOpened(chess.hashHex, requireNotNull(library.content(chess.hashHex)))
        library.wipe()
        assertTrue(library.apps.value.all { it.isBuiltIn })
        assertTrue(files.names().isEmpty() && opened.names().isEmpty())
    }
}

internal class MemoryFiles : MiniAppFiles {
    private val files = mutableMapOf<String, ByteArray>()
    override fun names() = files.keys.toList()
    /** The key store does not answer. */
    var isLocked = false
    override fun load(name: String) = if (isLocked) null else files[name]
    override fun save(name: String, bytes: ByteArray): Boolean {
        files[name] = bytes
        return true
    }

    override fun delete(name: String) {
        files -= name
    }
}
