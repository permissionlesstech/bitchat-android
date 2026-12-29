package com.bitchat.android.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatUiModeTest {

    @Test
    fun `persisted legacy values migrate cleanly to Paper and Matrix`() {
        assertEquals(ChatUiMode.Paper, ChatUiMode.fromPersisted(null))
        assertEquals(ChatUiMode.Paper, ChatUiMode.fromPersisted(""))
        assertEquals(ChatUiMode.Paper, ChatUiMode.fromPersisted("Bubbles"))
        assertEquals(ChatUiMode.Paper, ChatUiMode.fromPersisted("BUBBLES"))
        assertEquals(ChatUiMode.Paper, ChatUiMode.fromPersisted("Paper"))
        assertEquals(ChatUiMode.Paper, ChatUiMode.fromPersisted("unknown"))
        assertEquals(ChatUiMode.Matrix, ChatUiMode.fromPersisted("Matrix"))
        assertEquals(ChatUiMode.Matrix, ChatUiMode.fromPersisted("MATRIX"))
        assertEquals(ChatUiMode.Matrix, ChatUiMode.fromPersisted("matrix"))
    }

    @Test
    fun `paperPaletteFor selects all four brightness and theme combinations`() {
        assertEquals(LightPaperPalette, paperPaletteFor(darkTheme = false, mode = ChatUiMode.Paper))
        assertEquals(DarkPaperPalette, paperPaletteFor(darkTheme = true, mode = ChatUiMode.Paper))
        assertEquals(LightMatrixPalette, paperPaletteFor(darkTheme = false, mode = ChatUiMode.Matrix))
        assertEquals(DarkMatrixPalette, paperPaletteFor(darkTheme = true, mode = ChatUiMode.Matrix))
    }

    @Test
    fun `matrix palettes set expected oled black, pure white, and hairline flags`() {
        assertTrue(DarkMatrixPalette.isDark)
        assertTrue(DarkMatrixPalette.useCardHairline)
        assertFalse(LightMatrixPalette.isDark)
        assertTrue(LightMatrixPalette.useCardHairline)
        assertFalse(LightPaperPalette.useCardHairline)
        assertTrue(DarkPaperPalette.useCardHairline)
    }

    @Test
    fun `colorSchemeFor maps Material primary and background to active palette`() {
        assertEquals(LightPaperPalette.paper, LightBitchatColorScheme.background)
        assertEquals(LightPaperPalette.action, LightBitchatColorScheme.primary)
        assertEquals(DarkPaperPalette.paper, DarkBitchatColorScheme.background)
        assertEquals(DarkPaperPalette.action, DarkBitchatColorScheme.primary)
        assertEquals(LightMatrixPalette.paper, LightMatrixColorScheme.background)
        assertEquals(LightMatrixPalette.action, LightMatrixColorScheme.primary)
        assertEquals(DarkMatrixPalette.paper, DarkMatrixColorScheme.background)
        assertEquals(DarkMatrixPalette.action, DarkMatrixColorScheme.primary)
    }
}
