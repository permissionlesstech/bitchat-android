package com.bitchat.android.ui.reactions.emoji

import org.junit.Assert.assertEquals
import org.junit.Test

class PickerContentTest {
    private val smileys = EmojiSection(EmojiCategory.SMILEYS, listOf(EmojiChoice("😀"), EmojiChoice("👍", listOf("👍", "👍🏽"))))
    private val animals = EmojiSection(EmojiCategory.ANIMALS, listOf(EmojiChoice("🐱"), EmojiChoice("🐶"), EmojiChoice("🐭")))
    private val catalog = EmojiCatalog(listOf(smileys, animals))

    @Test
    fun `recently used comes first and every section starts at its label`() {
        val content = PickerContent.browse(catalog, recent = listOf("👍🏽", "🐶", "🦄")) { it.emoji }

        assertEquals(listOf(EmojiCategory.RECENT, EmojiCategory.SMILEYS, EmojiCategory.ANIMALS), content.categories)
        assertEquals(listOf(0, 3, 6), content.sectionStarts.toList())
        // An emoji no longer in the catalog is dropped from the recent list.
        assertEquals(
            listOf("👍🏽", "🐶"),
            content.items.subList(1, 3).map { (it as PickerItem.Cell).shown },
        )
    }

    @Test
    fun `every row maps to the section it is in, for the tab highlight`() {
        val content = PickerContent.browse(catalog, recent = emptyList()) { it.emoji }

        assertEquals(listOf(0, 0, 0, 1, 1, 1, 1), content.items.indices.map(content::sectionAt))
    }

    @Test
    fun `emoji show in the skin tone last picked`() {
        val content = PickerContent.browse(catalog, recent = emptyList()) { if (it.emoji == "👍") "👍🏽" else it.emoji }

        assertEquals("👍🏽", (content.items[2] as PickerItem.Cell).shown)
    }

    @Test
    fun `search results have a counted label, or nothing at all`() {
        val results = PickerContent.results(listOf(EmojiChoice("🐱"), EmojiChoice("🐶"))) { it.emoji }

        assertEquals(PickerItem.Label(null, 2), results.items.first())
        assertEquals(0, PickerContent.results(emptyList()) { it.emoji }.items.size)
    }
}
