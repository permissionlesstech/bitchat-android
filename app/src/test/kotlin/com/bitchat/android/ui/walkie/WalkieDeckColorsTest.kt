package com.bitchat.android.ui.walkie

import com.bitchat.android.ui.theme.ChatUiMode
import com.bitchat.android.ui.theme.paperPaletteFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkieDeckColorsTest {

    @Test
    fun matrixKeepsTheLitHardware() {
        assertSame(WalkieDeckColors.Dark, WalkieDeckColors.of(paperPaletteFor(true, ChatUiMode.Matrix)))
        assertSame(WalkieDeckColors.Light, WalkieDeckColors.of(paperPaletteFor(false, ChatUiMode.Matrix)))
        assertFalse(WalkieDeckColors.Dark.isFlat)
        assertFalse(WalkieDeckColors.Light.isFlat)
    }

    @Test
    fun paperIsFlatAndTakesItsColoursFromThePalette() {
        for (dark in listOf(true, false)) {
            val palette = paperPaletteFor(dark, ChatUiMode.Paper)
            val deck = WalkieDeckColors.of(palette)
            assertTrue(deck.isFlat)
            assertEquals(palette.card, deck.screenTop)
            assertEquals(palette.card, deck.screenBottom)
            assertEquals(palette.action, deck.disc)
            assertEquals(palette.onAction, deck.glyph)
            assertEquals(palette.action, deck.chipTuned)
        }
    }
}
