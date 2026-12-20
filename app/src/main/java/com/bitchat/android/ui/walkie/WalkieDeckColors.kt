package com.bitchat.android.ui.walkie

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * The walkie-talkie's hardware materials: a recessed well, the transmit puck, glass station chips
 * and an instrument screen.
 * Kept apart from the Material scheme because these are surfaces with depth (a lit top, a shaded
 * side), not flat roles. Each theme has its own set so the hardware reads in both.
 */
@Immutable
internal data class WalkieDeckColors(
    val isDark: Boolean,
    val wellTop: Color,
    val wellBottom: Color,
    val wellShadow: Color,
    val wellHighlight: Color,
    val capSide: Color,
    val capShadow: Color,
    val faceTop: Color,
    val faceBottom: Color,
    val faceHighlight: Color,
    val cancelTop: Color,
    val cancelBottom: Color,
    val label: Color,
    val labelDim: Color,
    val screenTop: Color,
    val screenBottom: Color,
    val screenShadow: Color,
    val screenRim: Color,
    val scanline: Color,
    val tick: Color,
    val tickMajor: Color,
    val silence: Color,
    /** A station chip at rest: a faint glass capsule. */
    val chipFill: Color,
    val chipBorder: Color,
    val chipText: Color,
    val chipTextTuned: Color,
    /** Empty slots where people will appear, and takes that were thrown away. */
    val ghost: Color,
    /** The glyph on the transmit puck at rest. */
    val glyph: Color,
    /** The top of the level meter, where a voice is close to clipping. */
    val hot: Color
) {
    companion object {
        val Dark = WalkieDeckColors(
            isDark = true,
            wellTop = Color(0xFF020302),
            wellBottom = Color(0xFF0A0D0A),
            wellShadow = Color(0xF2000000),
            wellHighlight = Color(0x10FFFFFF),
            capSide = Color(0xFF050705),
            capShadow = Color(0xB3000000),
            faceTop = Color(0xFF223024),
            faceBottom = Color(0xFF0D120D),
            faceHighlight = Color(0x29FFFFFF),
            cancelTop = Color(0xFFE0453B),
            cancelBottom = Color(0xFF8C1C16),
            label = Color(0xFFB8F5C1),
            labelDim = Color(0xFF5E7362),
            screenTop = Color(0xFF0B140C),
            screenBottom = Color(0xFF030503),
            screenShadow = Color(0xF2000000),
            screenRim = Color(0x1A32D74B),
            scanline = Color(0x06FFFFFF),
            tick = Color(0xFF2A3A2A),
            tickMajor = Color(0xFF4D5F4D),
            silence = Color(0xFF2C3A2C),
            chipFill = Color(0x09FFFFFF),
            chipBorder = Color(0x14FFFFFF),
            chipText = Color(0xFFA9B6AC),
            chipTextTuned = Color(0xFFFFFFFF),
            ghost = Color(0xFF3B463E),
            glyph = Color(0xFFB8F5C1),
            hot = Color(0xFFFF9F0A)
        )

        val Light = WalkieDeckColors(
            isDark = false,
            wellTop = Color(0xFFCDD4CD),
            wellBottom = Color(0xFFE4E9E4),
            wellShadow = Color(0x2B000000),
            wellHighlight = Color(0xB3FFFFFF),
            capSide = Color(0xFFB4BDB4),
            capShadow = Color(0x33000000),
            faceTop = Color(0xFFFFFFFF),
            faceBottom = Color(0xFFE5EBE5),
            faceHighlight = Color(0xFFFFFFFF),
            cancelTop = Color(0xFFFF6A60),
            cancelBottom = Color(0xFFD2342B),
            label = Color(0xFF1F5C2A),
            labelDim = Color(0xFF6F7D70),
            screenTop = Color(0xFFF4F8F4),
            screenBottom = Color(0xFFE6ECE6),
            screenShadow = Color(0x1A000000),
            screenRim = Color(0x33248A3D),
            scanline = Color(0x05000000),
            tick = Color(0xFFC9D2C9),
            tickMajor = Color(0xFF8E9A8E),
            silence = Color(0xFFB9C3B9),
            chipFill = Color(0x0A000000),
            chipBorder = Color(0x17000000),
            chipText = Color(0xFF55645A),
            chipTextTuned = Color(0xFF0E2414),
            ghost = Color(0xFFB3BCB2),
            glyph = Color(0xFF1F5C2A),
            hot = Color(0xFFE08600)
        )
    }
}

@Composable
internal fun walkieDeckColors(): WalkieDeckColors =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) WalkieDeckColors.Dark else WalkieDeckColors.Light
