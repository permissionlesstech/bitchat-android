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

    private val testFixturesRef = Regex("""testFixtures\(\s*${projectRef.pattern}\s*\)""")

    private fun projectDependencies(relativePath: String): List<String> =
        projectRef.findAll(stripComments(File(root, relativePath)).replace(testFixturesRef, ""))
            .map { it.groupValues[1] }.toList()

    private fun testFixtureDependencies(relativePath: String): List<String> =
        testFixturesRef.findAll(stripComments(File(root, relativePath))).map { it.groupValues[1] }.toList()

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
        val layers = listOf("domain", "protocol", "identity", "conversations", "voice", "mesh")
        layers.zipWithNext { below, module ->
            val buildFile = "core/$module/build.gradle.kts"
            assertEquals(":core:$module", listOf(":core:$below"), projectDependencies(buildFile))
            // Test fixtures never reach the apps, so they may come from any layer below.
            val lowerLayers = layers.takeWhile { it != module }.map { ":core:$it" }.toSet()
            assertEquals(":core:$module", emptySet<String>(), testFixtureDependencies(buildFile).toSet() - lowerLayers)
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
