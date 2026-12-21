package com.bitchat.android.ui.walkie

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.PaperSansFamily

/**
 * The walkie-talkie's materials: the talk key, the station chips and the screen. Kept apart from
 * the Material scheme because they are surfaces of one object rather than roles.
 *
 * In Matrix it is lit hardware: a phosphor screen with scanlines, glass chips and a glowing key.
 * In Paper it is flat stationery, drawn from the palette by [paper].
 */
@Immutable
internal data class WalkieDeckColors(
    val isDark: Boolean,
    /** Flat stationery: no scanlines, glass, glow or inner shadow. */
    val isFlat: Boolean,
    /** Names and statements; times and hints stay mono in every theme. */
    val nameFont: FontFamily,
    /** The panel the talk key sits in: flat, with a hairline rim. */
    val well: Color,
    val wellRim: Color,
    /** The talk key at rest, and the hairline time ring around it. */
    val disc: Color,
    val discRim: Color,
    val ring: Color,
    /** The talk key when letting go would cancel. */
    val cancel: Color,
    val label: Color,
    val labelDim: Color,
    val screenTop: Color,
    val screenBottom: Color,
    val screenShadow: Color,
    val screenRim: Color,
    val scanline: Color,
    val tickMajor: Color,
    val silence: Color,
    /** A station chip at rest: a faint glass capsule. */
    val chipFill: Color,
    val chipBorder: Color,
    val chipText: Color,
    val chipTextTuned: Color,
    /** Fill of the tuned chip, or null to tint its glass with the station's colour. */
    val chipTuned: Color?,
    /** Empty slots where people will appear, and takes that were thrown away. */
    val ghost: Color,
    /** The microphone on the talk key at rest. */
    val glyph: Color,
    /** The microphone on the lit key, or null for a dark shade of the key's own colour. */
    val glyphLit: Color?,
    /** The chevrons on the key when letting go would cancel. */
    val glyphCancel: Color
) {
    companion object {
        val Dark = WalkieDeckColors(
            isDark = true,
            isFlat = false,
            nameFont = BitchatFontFamily,
            well = Color(0xFF070A08),
            wellRim = Color(0x0FFFFFFF),
            disc = Color(0xFF111813),
            discRim = Color(0x17FFFFFF),
            ring = Color(0x14FFFFFF),
            cancel = Color(0xFFE5483E),
            label = Color(0xFFB8F5C1),
            labelDim = Color(0xFF5E7362),
            screenTop = Color(0xFF0B140C),
            screenBottom = Color(0xFF030503),
            screenShadow = Color(0xF2000000),
            screenRim = Color(0x1A32D74B),
            scanline = Color(0x06FFFFFF),
            tickMajor = Color(0xFF4D5F4D),
            silence = Color(0xFF2C3A2C),
            chipFill = Color(0x09FFFFFF),
            chipBorder = Color(0x14FFFFFF),
            chipText = Color(0xFFA9B6AC),
            chipTextTuned = Color(0xFFFFFFFF),
            chipTuned = null,
            ghost = Color(0xFF3B463E),
            glyph = Color(0xFF7FE39A),
            glyphLit = null,
            glyphCancel = Color(0xFF3A0805)
        )

        val Light = WalkieDeckColors(
            isDark = false,
            isFlat = false,
            nameFont = BitchatFontFamily,
            well = Color(0xFFF1F4F1),
            wellRim = Color(0x14000000),
            disc = Color(0xFFFFFFFF),
            discRim = Color(0x1F000000),
            ring = Color(0x17000000),
            cancel = Color(0xFFE5483E),
            label = Color(0xFF1F5C2A),
            labelDim = Color(0xFF6F7D70),
            screenTop = Color(0xFFF4F8F4),
            screenBottom = Color(0xFFE6ECE6),
            screenShadow = Color(0x1A000000),
            screenRim = Color(0x33248A3D),
            scanline = Color(0x05000000),
            tickMajor = Color(0xFF8E9A8E),
            silence = Color(0xFFB9C3B9),
            chipFill = Color(0x0A000000),
            chipBorder = Color(0x17000000),
            chipText = Color(0xFF55645A),
            chipTextTuned = Color(0xFF0E2414),
            chipTuned = null,
            ghost = Color(0xFFB3BCB2),
            glyph = Color(0xFF1F5C2A),
            glyphLit = Color.White,
            glyphCancel = Color.White
        )

        /** White card and ink on the page's own paper: the key is a solid button, as elsewhere. */
        fun paper(palette: PaperPalette) = WalkieDeckColors(
            isDark = palette.isDark,
            isFlat = true,
            nameFont = PaperSansFamily,
            well = Color.Transparent,
            wellRim = Color.Transparent,
            disc = palette.action,
            discRim = Color.Transparent,
            ring = palette.hairline,
            cancel = palette.accentRed,
            label = palette.ink,
            labelDim = palette.inkFaint,
            screenTop = palette.card,
            screenBottom = palette.card,
            screenShadow = Color.Transparent,
            screenRim = if (palette.useCardHairline) palette.hairline else Color.Transparent,
            scanline = Color.Transparent,
            tickMajor = palette.inkFaint,
            silence = palette.inkFaint.copy(alpha = 0.6f),
            chipFill = palette.card,
            chipBorder = palette.hairline,
            chipText = palette.inkMuted,
            chipTextTuned = palette.onAction,
            chipTuned = palette.action,
            ghost = palette.inkFaint.copy(alpha = 0.5f),
            glyph = palette.onAction,
            glyphLit = palette.onAccentOrange,
            glyphCancel = palette.onAccentRed
        )

        fun of(palette: PaperPalette): WalkieDeckColors = when {
            palette.flatInstruments -> paper(palette)
            palette.isDark -> Dark
            else -> Light
        }
    }
}

@Composable
internal fun walkieDeckColors(): WalkieDeckColors {
    val palette = LocalPaperPalette.current
    return remember(palette) { WalkieDeckColors.of(palette) }
}
