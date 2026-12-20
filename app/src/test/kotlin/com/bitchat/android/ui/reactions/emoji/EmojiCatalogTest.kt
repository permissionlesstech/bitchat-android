package com.bitchat.android.ui.reactions.emoji

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class EmojiCatalogTest {

    private fun section(csv: String, canDraw: (String) -> Boolean = { true }) =
        EmojiCatalog.parseSection(EmojiCategory.SMILEYS, csv, canDraw) { EmojiKeywords.of(it, Locale.ENGLISH) }

    @Test
    fun `variants start with the default form, whichever way the list writes them`() {
        val choices = section("👍,👍,👍🏻,👍🏿\n👋,👋🏻,👋🏿\n😀\n🤷,🤷").choices

        assertEquals(listOf("👍", "👍🏻", "👍🏿"), choices[0].variants)
        assertEquals(listOf("👋", "👋🏻", "👋🏿"), choices[1].variants)
        assertEquals(emptyList<String>(), choices[2].variants)
        assertEquals(emptyList<String>(), choices[3].variants)
    }

    @Test
    fun `emoji and variants the device cannot draw are left out`() {
        val choices = section("👍,👍,👍🏻,👍🏿\n🫠") { it != "👍🏿" && it != "🫠" }.choices

        assertEquals(listOf("👍"), choices.map { it.emoji })
        assertEquals(listOf("👍", "👍🏻"), choices.single().variants)
    }

    @Test
    fun `keywords come from character names, everyday words and country names`() {
        val thumbs = EmojiKeywords.of("👍", Locale.ENGLISH)
        assertTrue(thumbs, thumbs.split(' ').containsAll(listOf("thumbs", "up", "yes")))
        val heart = EmojiKeywords.of("❤️", Locale.ENGLISH)
        assertTrue(heart, "heart" in heart.split(' '))
        val flag = EmojiKeywords.of("🇨🇭", Locale.GERMAN)
        assertTrue(flag, flag.split(' ').containsAll(listOf("flag", "ch", "switzerland", "schweiz")))
    }

    @Test
    fun `search ranks whole words first and finds an emoji typed in`() {
        val catalog = EmojiCatalog(listOf(section("💔\n❤️\n🫶\n🐱\n🐈")))

        val hearts = catalog.search("heart").map { it.emoji }
        assertEquals(listOf("💔", "❤️", "🫶"), hearts.take(3))
        assertEquals(listOf("🐱", "🐈"), catalog.search("ca").map { it.emoji })
        assertEquals(listOf("🐱"), catalog.search(" 🐱 ").map { it.emoji })
        assertEquals(emptyList<EmojiChoice>(), catalog.search("   "))
        assertEquals(emptyList<EmojiChoice>(), catalog.search("zzzq"))
    }

    @Test
    fun `a variant leads back to the emoji it belongs to`() {
        val catalog = EmojiCatalog(listOf(section("👍,👍,👍🏻,👍🏿")))

        assertEquals("👍", catalog.choiceFor("👍🏿")?.emoji)
        assertNull(catalog.choiceFor("🐱"))
    }

    @Test
    fun `the bundled lists hold every category with skin tones and flags`() {
        val catalog = EmojiCatalog.read(Locale.ENGLISH, { true }) { name ->
            File(System.getProperty("user.dir"), "src/main/assets/emoji/$name.csv").readText()
        }

        assertEquals(EmojiCategory.entries - EmojiCategory.RECENT, catalog.sections.map { it.category })
        assertTrue(catalog.sections.all { it.choices.size > 50 })
        assertEquals(6, catalog.choiceFor("👍")?.variants?.size)
        assertEquals(26, catalog.choiceFor("🤝")?.variants?.size)
        assertTrue(catalog.search("japan").any { it.emoji == "🇯🇵" })
    }
}
