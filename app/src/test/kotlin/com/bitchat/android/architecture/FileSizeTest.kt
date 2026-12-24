package com.bitchat.android.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Keeps source files small. A file over [MAX_LINES] must be listed in
 * `app/src/test/resources/architecture/oversized-files.txt` with the size it had when it was
 * listed. Listed files may only shrink, and leave the list once they fit.
 *
 * Split a file by responsibility rather than adding it to the list.
 */
class FileSizeTest {

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val allowed: Map<String, Int> =
        File(root, "app/src/test/resources/architecture/oversized-files.txt").readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { line -> line.substringAfter(' ') to line.substringBefore(' ').toInt() }

    private val oversized: Map<String, Int> =
        listOf("app", "wear", "core/domain", "core/designsystem", "core/tor", "core/mesh")
            .flatMap { module -> listOf("main", "debug").map { File(root, "$module/src/$it") } }
            .flatMap { sources ->
                sources.walk().filter { it.extension == "kt" || it.extension == "java" }
            }
            .filterNot { VENDORED in it.invariantSeparatorsPath }
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.useLines { l -> l.count() } }
            .filterValues { it > MAX_LINES }

    @Test
    fun `no source file grows past the limit`() {
        val tooLong = oversized.filter { (path, lines) -> lines > (allowed[path] ?: MAX_LINES) }
            .map { (path, lines) -> "$path has $lines lines, limit ${allowed[path] ?: MAX_LINES}" }
        assertEquals(emptyList<String>(), tooLong.sorted())
    }

    @Test
    fun `files that fit again leave the list`() {
        assertEquals(emptyList<String>(), (allowed.keys - oversized.keys).sorted())
    }

    private companion object {
        const val MAX_LINES = 600
        const val VENDORED = "/noise/southernstorm/"
    }
}
