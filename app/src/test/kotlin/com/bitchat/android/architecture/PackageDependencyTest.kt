package com.bitchat.android.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Keeps the app's packages in layers: screens use the code below them, never the other way round. */
class PackageDependencyTest {

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val sources = File(root, "app/src/main/java/com/bitchat/android")

    @Test
    fun `nothing below the screens knows about them`() {
        val packages = sources.listFiles { file -> file.isDirectory }!!.map { it.name }.toSet()
        assertEquals("packages that no longer exist", emptySet<String>(), WITH_SCREENS - packages)

        val violations = (packages - WITH_SCREENS).flatMap { name ->
            File(sources, name).kotlinFiles().filter { SCREEN_REFERENCE.containsMatchIn(it.readText()) }
                .map { it.relativeTo(sources).invariantSeparatorsPath }
        }
        assertEquals(emptyList<String>(), violations.sorted())
    }

    /** `core/ui` is what the screens are built from. Only the theme comes from `ui`. */
    @Test
    fun `shared ui components know no feature`() {
        val violations = File(sources, "core").kotlinFiles().filter { FEATURE_REFERENCE.containsMatchIn(it.readText()) }
            .map { it.relativeTo(sources).invariantSeparatorsPath }
        assertEquals(emptyList<String>(), violations.sorted())
    }

    /** Otherwise a file could use a package's declarations without an import that shows it. */
    @Test
    fun `every file is in the folder of its package`() {
        val misplaced = MODULES.map { File(root, "$it/src/main/java") }.flatMap { folder ->
            folder.kotlinFiles().filterNot { file ->
                val path = file.parentFile!!.relativeTo(folder).invariantSeparatorsPath
                file.useLines { lines -> "package ${path.replace('/', '.')}" in lines.map(String::trim) }
            }.map { it.relativeTo(root).invariantSeparatorsPath }
        }
        assertEquals(emptyList<String>(), misplaced.sorted())
    }

    private fun File.kotlinFiles() = walk().filter { it.extension == "kt" }.toList()

    private companion object {
        /** `di` wires everything together; the others are made of screens or have some of their own. */
        val WITH_SCREENS = setOf("core", "di", "hotspot", "navigation", "onboarding", "ui")
        val SCREEN_REFERENCE = Regex("""com\.bitchat\.android\.(ui|core\.ui)\.""")
        val FEATURE_REFERENCE = Regex("""com\.bitchat\.android\.ui\.(?!theme\.)""")
        val MODULES = listOf("app", "wear", "core/domain", "core/designsystem", "core/tor", "core/mesh")
    }
}
