package com.bitchat.android.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * A translation that is out of step with the English crashes or misleads: a wrong placeholder throws
 * when the text is shown, and a text English no longer has is dead weight in every language. A text
 * that is only missing falls back to English, which lint reports.
 */
class TranslationSyncTest {
    private val resources = listOf(File("src/main/res"), File("app/src/main/res")).first(File::isDirectory)
    private val english = File(resources, "values/strings.xml").texts()
    private val translations = resources.listFiles().orEmpty()
        .map { File(it, "strings.xml") }
        .filter { it.parentFile.name.startsWith("values-") && it.isFile }
        .associate { it.parentFile.name to it.texts() }

    @Test
    fun `translations hold only texts that English has`() {
        assertTrue(translations.isNotEmpty())
        translations.forEach { (language, texts) ->
            assertEquals(language, emptySet<String>(), texts.keys - english.keys)
        }
    }

    @Test
    fun `every shipped locale translates every translatable English text`() {
        val translatableEnglish = File(resources, "values/strings.xml").translatableKeys()
        assertTrue(translatableEnglish.isNotEmpty())
        translations.forEach { (language, texts) ->
            assertEquals(
                "$language is missing English translations",
                emptySet<String>(),
                translatableEnglish - texts.keys,
            )
        }
    }

    @Test
    fun `translations use the placeholders of the English text`() {
        val problems = translations.flatMap { (language, texts) ->
            texts.flatMap { (name, forms) ->
                val expected = english[name].orEmpty().getValue(OTHER).placeholders()
                forms.filter { (quantity, text) ->
                    val actual = text.placeholders()
                    // "one" and its like may spell the number out.
                    if (quantity in SPELLED_OUT) !expected.containsAll(actual) else actual != expected
                }.map { (quantity, text) -> "$language $name $quantity: $text" }
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `no text loses the space it starts or ends with`() {
        val all = translations + ("values" to english)
        val problems = all.flatMap { (language, texts) ->
            texts.filterValues { forms ->
                // The build trims a text unless it is quoted.
                forms.values.any { it != it.trim() }
            }.keys.map { "$language $it" }
        }
        assertEquals(emptyList<String>(), problems)
    }

    /** Texts by name, each by its plural quantity; a plain text is all [OTHER]. */
    private fun File.texts(): Map<String, Map<String, String>> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(this).documentElement
        val nodes = root.childNodes
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
            .associate { element ->
                val items = element.getElementsByTagName("item")
                element.getAttribute("name") to if (items.length == 0) {
                    mapOf(OTHER to element.textContent)
                } else {
                    (0 until items.length).map { items.item(it) as Element }
                        .associate { it.getAttribute("quantity") to it.textContent }
                }
            }
    }

    private fun File.translatableKeys(): Set<String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(this).documentElement
        val nodes = root.childNodes
        return (0 until nodes.length)
            .mapNotNull { nodes.item(it) as? Element }
            .filter { it.getAttribute("translatable") != "false" }
            .map { it.getAttribute("name") }
            .toSet()
    }

    private fun String.placeholders(): List<String> =
        PLACEHOLDER.findAll(this).map { it.value }.sorted().toList()

    private companion object {
        const val OTHER = "other"
        val SPELLED_OUT = setOf("zero", "one", "two")
        val PLACEHOLDER = Regex("""%%|%(?:\d+\$)?[-,.0-9]*[a-zA-Z]""")
    }
}
