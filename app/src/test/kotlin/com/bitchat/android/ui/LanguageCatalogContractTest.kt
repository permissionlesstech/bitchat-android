package com.bitchat.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LanguageCatalogContractTest {
    private val resourcesDirectory = File("src/main/res")

    @Test
    fun `locale config contains every shipped locale exactly once`() {
        val shippedLanguageTags = resourcesDirectory
            .listFiles()
            .orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") }
            .mapNotNull { directory -> directory.name.toLanguageTagOrNull() }
            .toSet()

        val configuredLanguageTags = configuredLanguageTags()

        assertEquals(
            "Locale configuration must not contain duplicate entries",
            configuredLanguageTags.toSet().size,
            configuredLanguageTags.size,
        )
        // English lives in the unqualified `values/` folder, so no `values-en` announces it.
        assertEquals(shippedLanguageTags + "en", configuredLanguageTags.toSet())
    }

    @Test
    fun `language picker strings exist in every locale pack`() {
        val requiredKeys = setOf(
            "about_language",
            "about_app_language",
            "about_system_default",
        )

        resourcesDirectory
            .listFiles()
            .orEmpty()
            .filter { directory ->
                directory.isDirectory &&
                    (directory.name == "values" || directory.name.toLanguageTagOrNull() != null)
            }
            .forEach { directory ->
                val strings = File(directory, "strings.xml").readText()
                requiredKeys.forEach { key ->
                    assertTrue(
                        "$key is missing from ${directory.name}/strings.xml",
                        """name="$key""" in strings,
                    )
                }
            }
    }

    private fun configuredLanguageTags(): List<String> =
        Regex("""android:name="([^"]+)"""")
            .findAll(File(resourcesDirectory, "xml/locales_config.xml").readText())
            .map { match -> match.groupValues[1] }
            .toList()

    private fun String.toLanguageTagOrNull(): String? {
        if (!startsWith("values-") || this == "values-night") return null
        return removePrefix("values-")
            .split("-")
            .joinToString("-") { qualifier ->
                if (qualifier.startsWith("r") && qualifier.length == 3) {
                    qualifier.drop(1)
                } else {
                    qualifier
                }
            }
    }

    @Test
    fun `the unqualified strings behind the English entry are present`() {
        assertTrue("en" in configuredLanguageTags())
        assertTrue(File(resourcesDirectory, "values/strings.xml").isFile)
    }
}
