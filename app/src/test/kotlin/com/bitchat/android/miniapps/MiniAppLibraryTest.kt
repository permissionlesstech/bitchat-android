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
    private val assets = listOf(File("src/main/assets/mini_apps"), File("app/src/main/assets/mini_apps")).first(File::isDirectory)
    private fun library() = MiniAppLibrary({ File(assets, it).readBytes() }, files).also { it.load() }
    private val note = requireNotNull(MiniAppPackage.ofHtml("<!doctype html><title>Notes</title>".toByteArray()))

    @Test
    fun `every app that comes with BitChat can be shared`() {
        val apps = library().apps.value
        assertEquals(listOf("Chess", "Four in a row", "Sea battle", "Doodle wall"), apps.map { it.manifest.name })
        assertEquals(listOf(2, 2, 2, 0), apps.map { it.manifest.maxPlayers })
        apps.forEach { app ->
            val content = requireNotNull(library().content(app.hashHex))
            assertTrue(app.manifest.icon.isNotEmpty() && app.manifest.description.isNotEmpty())
            val invite = requireNotNull(MiniAppPackage.ofHtml(content)).invite(ByteArray(16))
            assertEquals(invite, MiniAppInvite.parse(invite.encode()))
        }
    }

    @Test
    fun `the apps that come with BitChat load nothing from elsewhere`() {
        library().apps.value.forEach { app ->
            val html = requireNotNull(library().content(app.hashHex)).decodeToString()
            assertFalse(app.manifest.name, Regex("https?://|\\bsrc=|@import|url\\(").containsMatchIn(html))
        }
    }

    @Test
    fun `the apps that come with BitChat have every text in every language of BitChat`() {
        val res = listOf(File("src/main/res"), File("app/src/main/res")).first(File::isDirectory)
        val languages = res.list().orEmpty().filter { it.startsWith("values-") && it != "values-night" }
            .map { it.removePrefix("values-").replace("-r", "-") }.toSet() - "zh-CN" + "en"
        library().apps.value.forEach { app ->
            val html = requireNotNull(library().content(app.hashHex)).decodeToString()
            val texts = Regex("^  '?([a-zA-Z-]+)'?: \"(.*)\",?$", RegexOption.MULTILINE)
                .findAll(html.substringAfter("const TEXTS = {").substringBefore("\n};"))
                .associate { it.groupValues[1] to it.groupValues[2].split('|') }
            assertEquals(app.manifest.name, languages, texts.keys)
            val english = texts.getValue("en")
            texts.forEach { (language, own) ->
                assertEquals("${app.manifest.name} $language", english.map { "{0}" in it }, own.map { "{0}" in it })
                assertTrue("${app.manifest.name} $language", own.none(String::isBlank))
            }
            Regex("""\bt\((?:'([^']+)'|"([^"]+)")""").findAll(html).forEach {
                val text = it.groupValues[1] + it.groupValues[2]
                assertTrue("${app.manifest.name}: $text", text in english)
            }
        }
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
        val library = MiniAppLibrary({ File(assets, it).readBytes() }, files)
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
        library.wipe()
        assertTrue(library.apps.value.all { it.isBuiltIn })
        assertTrue(files.names().isEmpty())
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
