package com.bitchat.android.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em
import org.junit.Assert.assertEquals
import org.junit.Test

class TypographySpacingTest {
    private val spaced = TextStyle(letterSpacing = 0.1.em)

    @Test
    fun `joined scripts carry no letter spacing`() {
        assertEquals(0.em, spaced.withSpacingFor("ar").letterSpacing)
        assertEquals(0.em, spaced.withSpacingFor("fa").letterSpacing)
        assertEquals(0.em, spaced.withSpacingFor("hi").letterSpacing)
    }

    @Test
    fun `other scripts keep it`() {
        assertEquals(0.1.em, spaced.withSpacingFor("en").letterSpacing)
        assertEquals(0.1.em, spaced.withSpacingFor("de").letterSpacing)
    }

    @Test
    fun `titles and display text follow the language of the type scale`() {
        val typography = paperTypography("ar")
        assertEquals(0.em, typography.titleLarge.letterSpacing)
        assertEquals(0.em, typography.displaySmall.letterSpacing)
    }

    @Test
    fun `mono labels and titles follow the language of the screen`() {
        try {
            PaperType.useLanguage("ur")
            assertEquals(0.em, PaperType.monoLabel.letterSpacing)
            assertEquals(0.em, PaperType.monoSection.letterSpacing)
            assertEquals(0.em, PaperType.title.letterSpacing)
            PaperType.useLanguage("en")
            assertEquals(0.08.em, PaperType.monoLabel.letterSpacing)
        } finally {
            PaperType.useLanguage(null)
        }
    }
}
