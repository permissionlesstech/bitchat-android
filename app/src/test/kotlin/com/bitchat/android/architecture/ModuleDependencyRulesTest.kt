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
 *   this order: each depends only on earlier ones, so there is no cycle (all shared with Wear)
 * - every module declares the modules it uses, instead of getting them through another one
 * - :wear depends only on them and :core:designsystem, and never copies :app sources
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
    fun meshLayersDependOnlyOnLowerLayers() {
        val layers = listOf("domain", "protocol", "identity", "conversations", "voice", "mesh")
        layers.forEachIndexed { index, module ->
            val buildFile = "core/$module/build.gradle.kts"
            val used = projectDependencies(buildFile) + testFixtureDependencies(buildFile)
            assertEquals(":core:$module", emptySet<String>(), used.toSet() - layers.take(index).map { ":core:$it" })
        }
    }

    @Test
    fun everyModuleDeclaresTheModulesItUses() {
        val sources = ProjectFiles.modules.associateWith { module ->
            File(root, "$module/src/main/java").walk().filter { it.extension == "kt" }.map(::Source).toList()
        }.filterValues { it.isNotEmpty() }
        val declaredIn = sources.flatMap { (module, files) ->
            files.flatMap { file -> file.declarations.map { it to module } }
        }.groupBy({ it.first }, { ":" + it.second.replace('/', ':') })

        val undeclared = sources.mapValues { (module, files) ->
            val known = projectDependencies("$module/build.gradle.kts") + (":" + module.replace('/', ':'))
            // Two modules can declare functions of the same full name. Either one will do.
            files.flatMap { it.references }.toSet().mapNotNull { declaredIn[it] }
                .filter { owners -> owners.none(known::contains) }.flatten().toSet()
        }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, Set<String>>(), undeclared)
    }

    /** The full names of what a file declares at its top level, and of what it mentions. */
    private class Source(file: File) {
        private val text = file.readText()
        private val packageName = PACKAGE.find(text)!!.groupValues[1]

        val declarations = DECLARATION.findAll(text).map { "$packageName.${it.groupValues[1]}" }.toSet()

        /** Every prefix too, because a mention can go on to a member. */
        val references = REFERENCE.findAll(text.replace(PACKAGE, "")).flatMap { match ->
            generateSequence(match.value) { it.substringBeforeLast('.', "").ifEmpty { null } }
        }.toSet()
    }

    @Test
    fun wearConsumesCoreModulesWithoutSourceCopyTask() {
        val deps = projectDependencies("wear/build.gradle.kts").toSet()
        val shared = listOf("domain", "designsystem", "protocol", "identity", "conversations", "voice", "mesh")
        assertEquals(emptySet<String>(), deps - shared.map { ":core:$it" }.toSet())
        val wearBuild = stripComments(File(root, "wear/build.gradle.kts"))
        assertTrue(
            "wear must consume the :core modules directly rather than mirroring :app sources",
            !wearBuild.contains("syncSharedAppSources")
        )
    }

    private companion object {
        val PACKAGE = Regex("""^package (\S+)""", RegexOption.MULTILINE)
        val REFERENCE = Regex("""com\.bitchat\.(?:\w+\.)+\w+""")
        /** Only top-level declarations start a line: the others are indented. */
        val DECLARATION = Regex(
            """^(?:@\S+ )*(?:[a-z]+ )*(?:class|interface|object|typealias|fun|val|var) (?:<.*?> )?(?:[\w.<>?*, ]+\.)?(\w+)""",
            RegexOption.MULTILINE
        )
    }
}
