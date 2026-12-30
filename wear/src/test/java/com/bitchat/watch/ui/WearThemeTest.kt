package com.bitchat.watch.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.theme.avatarWash
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.watch.ui.theme.BitchatWearColorScheme
import com.bitchat.watch.ui.theme.WearPaperPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WearThemeTest {
    private val palette = WearPaperPalette

    @Test
    fun `the page is true black`() {
        assertEquals(Color.Black, palette.paper)
        assertEquals(Color.Black, BitchatWearColorScheme.background)
    }

    @Test
    fun `text is readable on every surface`() {
        val texts = listOf(
            palette.ink, palette.inkMuted, palette.inkFaint,
            palette.accentGreen, palette.accentOrange, palette.accentRed,
        )
        for (surface in listOf(palette.paper, palette.card, palette.sunken)) {
            texts.forEach { assertReadable(it, surface, 4.5f) }
        }
        assertReadable(palette.onAccentRed, palette.accentRed, 4.5f)
        // Near its limit the walkie-talkie's key turns orange under the same glyph.
        assertReadable(palette.onAccentRed, palette.accentOrange, 4.5f)
    }

    @Test
    fun `a person's hue is readable as a name and on their avatar`() {
        repeat(360) { number ->
            val hue = colorForPeer(PeerIdentity.mesh("%016x".format(number * 7919L)), palette)
            assertReadable(hue, palette.paper, 4.5f)
            // The initial is a picture; the name stands beside it.
            assertReadable(hue, avatarWash(hue, palette), 3f)
        }
    }

    private fun assertReadable(text: Color, surface: Color, least: Float) {
        val (dark, light) = listOf(text.luminance(), surface.luminance()).sorted()
        val ratio = (light + 0.05f) / (dark + 0.05f)
        assertTrue("$text on $surface is $ratio", ratio >= least)
    }
}
