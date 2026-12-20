package com.bitchat.android.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.bitchat.android.ui.PeerIdentity

/**
 * Soft Paper colour tokens for the Android phone client.
 *
 * Kept separate from `:core:designsystem`'s cross-platform [BitchatPalette] so the Wear OS client
 * keeps its true-black OLED palette without inheriting or overriding phone-only tokens.
 *
 * Every accent fill carries an explicit paired foreground (`onAccent*`) so buttons, swipe actions,
 * and badges stay WCAG AA legible in both day and night themes.
 */
@Immutable
data class PaperPalette(
    /** True for the night variant; used where the two variants differ in technique (shadow vs hairline). */
    val isDark: Boolean,

    // MARK: - Paper surfaces
    /** The page itself: warm off-white by day, warm charcoal at night. */
    val paper: Color,
    /** A card sitting on the paper: other people's bubbles, grouped rows, sheets' content blocks. */
    val card: Color,
    /** A recessed well inside a card: inline chips, input wells, quoted blocks, file glyphs. */
    val sunken: Color,
    /** One-pixel rules and card outlines. */
    val hairline: Color,

    // MARK: - Ink
    /** Primary text and the fill of the user's own bubbles and primary buttons. */
    val ink: Color,
    /** Text and glyphs drawn on [ink]. */
    val onInk: Color,
    /** Secondary text: subtitles, quotes, body copy in explanations. */
    val inkMuted: Color,
    /** Tertiary text: mono labels, timestamps, placeholders. Meets WCAG AA on paper, card, and sunken. */
    val inkFaint: Color,

    // MARK: - Accents & paired foregrounds
    /** The single positive accent: links, "connected", success, the live dot. */
    val accentGreen: Color,
    val onAccentGreen: Color,
    /** Self, mentions targeting you, unread DMs. */
    val accentOrange: Color,
    val onAccentOrange: Color,
    /** Nostr reachability and bridge transport. */
    val accentPurple: Color,
    val onAccentPurple: Color,
    /** Failures and destructive actions. Warm, never pure red. */
    val accentRed: Color,
    val onAccentRed: Color,

    /** Shadow tint for elevated cards in the day variant. */
    val shadow: Color,

    // MARK: - Deterministic peer colors
    val peerColors: PeerColorStyle,
) {
    /** Projects the shared subset into `:core:designsystem`'s [BitchatPalette] for shared helpers. */
    internal fun toLegacyPalette(): BitchatPalette = BitchatPalette(
        inputOutline = hairline,
        inputOutlineFocused = if (isDark) Color(0xFF44403B) else Color(0xFFC9C4BA),
        inputSurface = card,
        inputSurfaceFocused = if (isDark) Color(0xFF22211E) else card,
        inputButton = sunken,
        textTertiary = inkFaint,
        accentOrange = accentOrange,
        accentPurple = accentPurple,
        peerColors = peerColors,
    )
}

private val DayInk = Color(0xFF141414)
private val NightInk = Color(0xFFF2EFEA)

val LightPaperPalette = PaperPalette(
    isDark = false,
    paper = Color(0xFFF4F2EE),
    card = Color(0xFFFFFFFF),
    sunken = Color(0xFFEBE7DF),
    hairline = Color(0xFFE2DED6),
    ink = DayInk,
    onInk = Color(0xFFF4F2EE),
    inkMuted = Color(0xFF5C5850),
    inkFaint = Color(0xFF6B6760),
    accentGreen = Color(0xFF1B7E36),
    onAccentGreen = Color.White,
    accentOrange = Color(0xFFB54E08),
    onAccentOrange = Color.White,
    accentPurple = Color(0xFF7B42B5),
    onAccentPurple = Color.White,
    accentRed = Color(0xFFC7320A),
    onAccentRed = Color.White,
    shadow = Color(0xFF141414),
    peerColors = PeerColorStyle(saturation = 0.62f, value = 0.55f),
)

val DarkPaperPalette = PaperPalette(
    isDark = true,
    paper = Color(0xFF121110),
    card = Color(0xFF1D1C1A),
    sunken = Color(0xFF282623),
    hairline = Color(0xFF2E2B28),
    ink = NightInk,
    onInk = Color(0xFF141414),
    inkMuted = Color(0xFFB5B0A8),
    inkFaint = Color(0xFF969188),
    accentGreen = Color(0xFF5BC97A),
    onAccentGreen = Color(0xFF0B1F10),
    accentOrange = Color(0xFFFF9F43),
    onAccentOrange = Color(0xFF141414),
    accentPurple = Color(0xFFC08CF2),
    onAccentPurple = Color(0xFF141414),
    accentRed = Color(0xFFFF7A59),
    onAccentRed = Color(0xFF141414),
    shadow = Color(0xFF000000),
    peerColors = PeerColorStyle(saturation = 0.45f, value = 0.85f),
)

val LocalPaperPalette = staticCompositionLocalOf { DarkPaperPalette }

/** Convenience overload for phone callers holding a [PaperPalette]. */
fun colorForPeer(identity: PeerIdentity, palette: PaperPalette): Color =
    colorForPeer(identity, palette.peerColors)
