package com.bitchat.android.ui.chess

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class ChessContrastTest {
    @Test
    fun greenTextMeetsContrastOnChessSurfaces() {
        val foreground = ChessThemeColors.TextGreen
        for ((name, background) in listOf(
            "background" to ChessThemeColors.Background,
            "surface" to ChessThemeColors.Surface,
            "elevated" to ChessThemeColors.SurfaceElevated
        )) {
            val ratio = contrastRatio(foreground, background)
            assertTrue("$name contrast is ${"%.2f".format(ratio)}:1", ratio >= 4.5)
        }
    }

    @Test
    fun whiteTextMeetsContrastOnTheGreenButtonFill() {
        val ratio = contrastRatio(Color.White, ChessThemeColors.PrimaryGreen)
        assertTrue("button contrast is ${"%.2f".format(ratio)}:1", ratio >= 4.5)
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun channel(v: Float): Double =
            if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }
}
