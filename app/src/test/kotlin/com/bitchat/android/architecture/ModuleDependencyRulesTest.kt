package com.bitchat.android.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Check production dependencies separately from shared test fixtures. */
class ModuleDependencyRulesTest {

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val projectRef = Regex("""(?m)^\s*(?:api|implementation)\(\s*project\(\s*"(:[^"]+)"\s*\)""")

    private fun stripComments(buildFile: File): String =
        buildFile.readText()
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .lineSequence()
            .map { it.substringBefore("//") }
            .joinToString("\n")

    private fun projectDependencies(relativePath: String): List<String> =
        projectRef.findAll(stripComments(File(root, relativePath))).map { it.groupValues[1] }.toList()

    @Test
    fun domainIsALeaf() {
        assertEquals(emptyList<String>(), projectDependencies("core/domain/build.gradle.kts"))
    }

    @Test
    fun torIsALeaf() {
        assertEquals(emptyList<String>(), projectDependencies("core/tor/build.gradle.kts"))
    }

    @Test
    fun designSystemDependsOnlyOnDomainAndNoMaterial3() {
        val code = stripComments(File(root, "core/designsystem/build.gradle.kts"))
        assertEquals(listOf(":core:domain"), projectDependencies("core/designsystem/build.gradle.kts"))
        assertFalse(
            ":core:designsystem is shared with Wear and must not depend on Material3",
            code.contains("material3", ignoreCase = true)
        )
    }

    private val layers = listOf("domain", "protocol", "identity", "conversations", "voice", "mesh")

    @Test
    fun sharedLayersOnlyDependOnEarlierLayers() {
        layers.forEachIndexed { index, module ->
            val allowed = layers.take(index).map { ":core:$it" }
            val dependencies = projectDependencies("core/$module/build.gradle.kts")
            assertTrue("Unexpected dependencies of $module: ${dependencies - allowed}", allowed.containsAll(dependencies))
        }
    }

    @Test
    fun clientsDeclareSharedLayersDirectly() {
        val shared = layers.map { ":core:$it" }.toSet() + ":core:designsystem"
        assertEquals(shared, projectDependencies("wear/build.gradle.kts").toSet())
        assertEquals(shared + ":core:tor", projectDependencies("app/build.gradle.kts").toSet())
        val wearBuild = stripComments(File(root, "wear/build.gradle.kts"))
        assertFalse("Wear must consume shared modules directly", wearBuild.contains("syncSharedAppSources"))
    }
}
