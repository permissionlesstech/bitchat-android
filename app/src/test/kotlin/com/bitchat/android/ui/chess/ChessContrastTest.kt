package com.bitchat.android.ui.chess

import androidx.compose.ui.graphics.Color
import com.bitchat.android.ui.theme.DarkMatrixPalette
import com.bitchat.android.ui.theme.DarkPaperPalette
import com.bitchat.android.ui.theme.LightMatrixPalette
import com.bitchat.android.ui.theme.LightPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class ChessContrastTest {
    @Test
    fun chessTextMeetsContrastOnEveryAppPalette() {
        for (palette in listOf(LightPaperPalette, DarkPaperPalette, LightMatrixPalette, DarkMatrixPalette)) {
            val colors = chessPaletteColors(palette)
            for ((name, background) in listOf(
                "background" to colors.background,
                "surface" to colors.surface,
                "elevated" to colors.surfaceElevated
            )) {
                val primary = contrastRatio(colors.textPrimary, background)
                val secondary = contrastRatio(colors.textSecondary, background)
                val accent = contrastRatio(colors.textGreen, background)
                assertTrue("${paletteName(palette)} $name primary is ${"%.2f".format(primary)}:1", primary >= 4.5)
                assertTrue("${paletteName(palette)} $name secondary is ${"%.2f".format(secondary)}:1", secondary >= 4.5)
                assertTrue("${paletteName(palette)} $name accent is ${"%.2f".format(accent)}:1", accent >= 3.0)
            }
            val button = contrastRatio(colors.onPrimary, colors.primary)
            assertTrue("${paletteName(palette)} button contrast is ${"%.2f".format(button)}:1", button >= 4.5)
            val selectedMove = contrastRatio(colors.onPrimary, colors.primary)
            assertTrue("${paletteName(palette)} selected move is ${"%.2f".format(selectedMove)}:1", selectedMove >= 4.5)
            val runningClock = contrastRatio(colors.onInk, colors.textPrimary)
            assertTrue("${paletteName(palette)} running clock is ${"%.2f".format(runningClock)}:1", runningClock >= 4.5)
            val lowClock = contrastRatio(colors.onPrimary, colors.checkRed)
            assertTrue("${paletteName(palette)} low clock is ${"%.2f".format(lowClock)}:1", lowClock >= 4.5)
        }
    }

    private fun paletteName(palette: PaperPalette): String = when (palette) {
        LightPaperPalette -> "light paper"
        DarkPaperPalette -> "dark paper"
        LightMatrixPalette -> "light matrix"
        else -> "dark matrix"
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
