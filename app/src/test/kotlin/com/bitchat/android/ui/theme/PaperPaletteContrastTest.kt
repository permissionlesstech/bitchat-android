package com.bitchat.android.ui.theme

import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Verifies WCAG 2.1 AA contrast (>= 4.5:1 for normal text) across every foreground/background
 * token pair in all four phone palettes:
 * [LightPaperPalette], [DarkPaperPalette], [LightMatrixPalette], and [DarkMatrixPalette].
 */
class PaperPaletteContrastTest {

    @Test
    fun lightPaperPaletteMeetsWcagAA() {
        assertPaletteContrast("LightPaper", LightPaperPalette)
    }

    @Test
    fun darkPaperPaletteMeetsWcagAA() {
        assertPaletteContrast("DarkPaper", DarkPaperPalette)
    }

    @Test
    fun lightMatrixPaletteMeetsWcagAA() {
        assertPaletteContrast("LightMatrix", LightMatrixPalette)
    }

    @Test
    fun darkMatrixPaletteMeetsWcagAA() {
        assertPaletteContrast("DarkMatrix", DarkMatrixPalette)
    }

    @Test
    fun sosLabelStaysReadableWhileTheButtonFills() {
        for (p in listOf(LightPaperPalette, DarkPaperPalette, LightMatrixPalette, DarkMatrixPalette)) {
            val filled = p.sosHoldFill.compositeOver(p.accentRed)
            val ratio = contrastRatio(p.onAccentRed, filled)
            assertTrue("SOS label on $filled is $ratio", ratio >= 4.5)
        }
    }

    @Test
    fun anOffSwitchStaysVisible() {
        // WCAG 1.4.11: a control's parts need 3:1 against what is next to them. An off switch is
        // an inkMuted knob and outline on a sunken track, sitting on a card.
        for (p in listOf(LightPaperPalette, DarkPaperPalette, LightMatrixPalette, DarkMatrixPalette)) {
            val onTrack = contrastRatio(p.inkMuted, p.sunken)
            val onCard = contrastRatio(p.inkMuted, p.card)
            assertTrue("off knob on its track is $onTrack in $p", onTrack >= 3.0)
            assertTrue("off outline on the card is $onCard in $p", onCard >= 3.0)
        }
    }

    @Test
    fun aPrivateMessageOverTheInternetIsMarkedVisibly() {
        // The purple padlock on the composer's sunken disc.
        for (p in listOf(LightPaperPalette, DarkPaperPalette, LightMatrixPalette, DarkMatrixPalette)) {
            val ratio = contrastRatio(p.accentPurple, p.sunken)
            assertTrue("padlock on its disc is $ratio in $p", ratio >= 3.0)
        }
    }

    @Test
    fun paperSpendsGreenOnlyOnThingsThatWork() {
        for (p in listOf(LightPaperPalette, DarkPaperPalette)) {
            for (color in listOf(p.action, p.selfBubble, p.sectionLabel, p.instrument, p.link)) {
                assertFalse("$color reads as green", isGreen(color))
            }
            assertTrue("accentGreen stays green", isGreen(p.accentGreen))
        }
        for (p in listOf(LightMatrixPalette, DarkMatrixPalette)) {
            for (color in listOf(p.action, p.selfBubble, p.sectionLabel, p.instrument, p.link)) {
                assertTrue("$color should be green", isGreen(color))
            }
        }
    }

    /** Green clearly leads both other channels. */
    private fun isGreen(c: Color): Boolean = c.green > c.red + 0.08f && c.green > c.blue + 0.08f

    private fun assertPaletteContrast(name: String, p: PaperPalette) {
        val surfaces = listOf(
            "paper" to p.paper,
            "card" to p.card,
            "sunken" to p.sunken,
            "composerSurface" to p.composerSurface,
        )
        val inks = listOf("ink" to p.ink, "inkMuted" to p.inkMuted, "inkFaint" to p.inkFaint)
        for ((fgName, fg) in inks) {
            for ((bgName, bg) in surfaces) {
                assertContrast("$name $fgName on $bgName", fg, bg, minRatio = 4.5)
            }
        }
        assertContrast("$name onInk on ink", p.onInk, p.ink, minRatio = 4.5)
        assertContrast("$name onAction on action", p.onAction, p.action, minRatio = 4.5)
        assertContrast("$name onSelfBubble on selfBubble", p.onSelfBubble, p.selfBubble, minRatio = 4.5)
        assertContrast(
            "$name onSegmentedThumb on segmentedThumb",
            p.onSegmentedThumb,
            p.segmentedThumb,
            minRatio = 4.5,
        )
        assertContrast("$name sectionLabel on paper", p.sectionLabel, p.paper, minRatio = 4.5)
        assertContrast("$name action on paper", p.action, p.paper, minRatio = 4.5)
        assertContrast("$name action on card", p.action, p.card, minRatio = 4.5)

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
        for ((bgName, bg) in listOf("paper" to p.paper, "card" to p.card)) {
            assertContrast("$name link on $bgName", p.link, bg, minRatio = 4.5)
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
