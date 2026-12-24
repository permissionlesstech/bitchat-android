package com.bitchat.android.hotspot

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HotspotPageLanguagesTest {
    private val supported =
        listOf("de", "fil", "he", "id", "pa-PK", "pt", "pt-BR", "ur", "zh", "zh-CN", "zh-TW", "en")

    @Test
    fun `the language the visitor prefers wins, whatever the order of the header`() {
        assertEquals("de", choose("de-AT,de;q=0.9,en;q=0.8"))
        assertEquals("he", choose("en;q=0.2, de;q=0.5, he;q=0.9"))
        assertEquals("en", choose("en-US,en;q=0.9,de;q=0.8"))
        assertEquals("the first of two equals", "ur", choose("ur;q=0.5,de;q=0.5"))
    }

    @Test
    fun `languages we don't have are skipped`() {
        assertEquals("de", choose("is,da;q=0.9,de;q=0.1"))
        assertNull(choose("is,da;q=0.9,*;q=0.1"))
    }

    @Test
    fun `a language the visitor refuses is not chosen`() {
        assertEquals("de", choose("en;q=0,de;q=0.1"))
        assertNull(choose("en;q=0.000"))
    }

    @Test
    fun `each Chinese script gets its own page`() {
        listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-HK", "zh-Hant-CN").forEach {
            assertEquals(it, "zh-TW", choose(it))
        }
        listOf("zh-CN", "zh-Hans-CN").forEach { assertEquals(it, "zh-CN", choose(it)) }
        listOf("zh", "zh-SG", "zh-Hans", "zh-Hans-HK").forEach { assertEquals(it, "zh", choose(it)) }
    }

    @Test
    fun `Portuguese outside Brazil is European`() {
        assertEquals("pt-BR", choose("pt-BR,pt;q=0.9"))
        listOf("pt", "pt-PT", "pt-AO").forEach { assertEquals(it, "pt", choose(it)) }
    }

    @Test
    fun `Punjabi is offered only to those who read it in Arabic script`() {
        listOf("pa-PK", "pa-Arab", "pa-Arab-PK").forEach { assertEquals(it, "pa-PK", choose(it)) }
        assertEquals("en", choose("pa-IN,pa;q=0.9,en;q=0.8"))
    }

    @Test
    fun `old and new codes mean the same language`() {
        listOf("iw", "he", "he-IL").forEach { assertEquals(it, "he", choose(it)) }
        listOf("in", "id", "in-ID").forEach { assertEquals(it, "id", choose(it)) }
        listOf("tl", "fil", "fil-PH").forEach { assertEquals(it, "fil", choose(it)) }
    }

    @Test
    fun `case and spaces don't matter`() {
        assertEquals("pt-BR", choose(" PT-br ; Q=0.8 , en ; q=0.7 "))
    }

    @Test
    fun `a header that can't be read asks for nothing`() {
        listOf(
            null, "", ",,,", ";q=1", "*", "de;q=2", "de;q=-1", "de;q=NaN", "de_DE", "../de", "<script>",
            "\u0000", "d", "x-de", "de;level=1", "de-".repeat(3), "de,".repeat(5000), "a".repeat(100_000),
        ).forEach { assertNull(it?.take(20), choose(it)) }
    }

    @Test
    fun `what can't be read doesn't hide what can`() {
        assertEquals("de", choose("\"><script>alert(1)</script>,en;q=x,de;q=0.3"))
    }

    @Test
    fun `right to left follows the script`() {
        listOf("ar", "fa", "he", "ur", "pa-PK").forEach {
            assertTrue(it, HotspotPageLanguages.isRightToLeft(it))
        }
        listOf("en", "de", "hi", "zh-TW").forEach { assertFalse(it, HotspotPageLanguages.isRightToLeft(it)) }
    }

    private fun choose(header: String?) =
        HotspotPageLanguages.bestMatch(HotspotPageLanguages.parseAcceptLanguage(header), supported)
}
