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
 * - :core:mesh depends only on :core:domain (shared with Wear)
 * - :wear depends on :core:{domain,designsystem,mesh} and never copies :app sources
 */
class ModuleDependencyRulesTest {

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val projectRef = Regex("""project\(\s*"(:[^"]+)"\s*\)""")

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

    @Test
    fun meshDependsOnlyOnDomain() {
        assertEquals(listOf(":core:domain"), projectDependencies("core/mesh/build.gradle.kts"))
    }

    @Test
    fun wearConsumesCoreModulesWithoutSourceCopyTask() {
        val deps = projectDependencies("wear/build.gradle.kts").toSet()
        assertEquals(setOf(":core:domain", ":core:designsystem", ":core:mesh"), deps)
        val wearBuild = stripComments(File(root, "wear/build.gradle.kts"))
        assertTrue(
            "wear must consume :core:mesh directly rather than mirroring :app sources",
            !wearBuild.contains("syncSharedAppSources")
        )
    }
}
