package com.bitchat.android.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Enforces the module dependency DAG across :core:* modules:
 * - :core:domain is a leaf (no project dependencies)
 * - :core:tor is a leaf (no project dependencies)
 * - :core:designsystem depends only on :core:domain and never on Material3 (shared with Wear)
 * - :core:protocol, :core:identity, :core:conversations, :core:voice and :core:mesh are layers in
 *   this order: each depends only on the one before it (all shared with Wear)
 * - :wear depends on all of them and :core:designsystem, and never copies :app sources
 */
class ModuleDependencyRulesTest {

    private val root = ProjectFiles.root

    private val projectRef = Regex("""project\(\s*"(:[^"]+)"\s*\)""")

    private fun stripComments(buildFile: File): String =
        buildFile.readText()
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .lineSequence()
            .map { it.substringBefore("//") }
            .joinToString("\n")

    private fun projectDependencies(relativePath: String, ignoreTests: Boolean = false): List<String> =
        stripComments(File(root, relativePath)).lines()
            .filterNot { ignoreTests && it.trim().startsWith("testImplementation") }
            .flatMap { line -> projectRef.findAll(line).map { it.groupValues[1] } }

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

    @Test
    fun meshLayersDependOnlyOnTheLayerBelow() {
        listOf("domain", "protocol", "identity", "conversations", "voice", "mesh").zipWithNext { below, module ->
            // Test fixtures of a lower layer are fine; they never reach the apps.
            val dependencies = projectDependencies("core/$module/build.gradle.kts", ignoreTests = true)
            assertEquals(":core:$module", listOf(":core:$below"), dependencies)
        }
    }

    @Test
    fun wearConsumesCoreModulesWithoutSourceCopyTask() {
        val deps = projectDependencies("wear/build.gradle.kts").toSet()
        val shared = listOf("domain", "designsystem", "protocol", "identity", "conversations", "voice", "mesh")
        assertEquals(shared.map { ":core:$it" }.toSet(), deps)
        val wearBuild = stripComments(File(root, "wear/build.gradle.kts"))
        assertTrue(
            "wear must consume the :core modules directly rather than mirroring :app sources",
            !wearBuild.contains("syncSharedAppSources")
        )
    }
}
