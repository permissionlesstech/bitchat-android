package com.bitchat.android.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Verifies WCAG 2.1 AA contrast (>= 4.5:1 for normal text) across every foreground/background
 * token pair in [LightPaperPalette] and [DarkPaperPalette].
 */
class PaperPaletteContrastTest {

    @Test
    fun lightPaletteMeetsWcagAA() {
        assertPaletteContrast("Light", LightPaperPalette)
    }

    @Test
    fun darkPaletteMeetsWcagAA() {
        assertPaletteContrast("Dark", DarkPaperPalette)
    }

    private fun assertPaletteContrast(name: String, p: PaperPalette) {
        val surfaces = listOf("paper" to p.paper, "card" to p.card, "sunken" to p.sunken)
        val inks = listOf("ink" to p.ink, "inkMuted" to p.inkMuted, "inkFaint" to p.inkFaint)
        for ((fgName, fg) in inks) {
            for ((bgName, bg) in surfaces) {
                assertContrast("$name $fgName on $bgName", fg, bg, minRatio = 4.5)
            }
        }
        assertContrast("$name onInk on ink", p.onInk, p.ink, minRatio = 4.5)

        val accents = listOf(
            Triple("accentGreen", p.accentGreen, p.onAccentGreen),
            Triple("accentOrange", p.accentOrange, p.onAccentOrange),
            Triple("accentPurple", p.accentPurple, p.onAccentPurple),
            Triple("accentRed", p.accentRed, p.onAccentRed),
        )
        for ((accentName, accent, onAccent) in accents) {
            assertContrast("$name on-$accentName on $accentName", onAccent, accent, minRatio = 4.5)
            assertContrast("$name $accentName on paper", accent, p.paper, minRatio = 4.5)
            assertContrast("$name $accentName on card", accent, p.card, minRatio = 4.5)
        }
    }

    private fun assertContrast(label: String, fg: Color, bg: Color, minRatio: Double) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label contrast ratio is ${"%.2f".format(ratio)}:1 (expected >= $minRatio:1)",
            ratio >= minRatio,
        )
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
