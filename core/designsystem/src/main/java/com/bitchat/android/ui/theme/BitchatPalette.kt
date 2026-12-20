package com.bitchat.android.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Soft Paper colour tokens that have no faithful Material 3 semantic role.
 *
 * The design language is two tones and very little noise: warm paper behind everything, white
 * cards (or lifted charcoal at night) for other people's content and grouped settings, and solid
 * ink for the user's own voice. Colour is spent only where it carries meaning: a peer's identity
 * dot, mentions, a reply rail, the green "it worked" accent and the warm red of a failure.
 *
 * Standard backgrounds, surfaces, text, outlines and errors stay in
 * [androidx.compose.material3.MaterialTheme.colorScheme] so stock Material components inherit
 * the right defaults.
 */
@Immutable
data class BitchatPalette(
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
    /** Tertiary text: mono labels, timestamps, placeholders. */
    val inkFaint: Color,

    // MARK: - Accents
    /** The single positive accent: links, "connected", success, the live dot. */
    val accentGreen: Color,
    /** Self, mentions targeting you, unread DMs. */
    val accentOrange: Color,
    /** Nostr reachability. */
    val accentPurple: Color,
    /** Failures and destructive actions. Warm, never pure red. */
    val accentRed: Color,
    /** Shadow tint for elevated cards in the day variant. */
    val shadow: Color,

    // MARK: - Form controls (kept for existing call sites)
    val inputOutline: Color,
    val inputOutlineFocused: Color,
    val inputSurface: Color,
    val inputSurfaceFocused: Color,
    val inputButton: Color,

    /** Timestamps, placeholders, section labels, disabled states. Alias of [inkFaint]. */
    val textTertiary: Color,

    // MARK: - Deterministic peer colors
    /**
     * Saturation/value applied after deriving a peer's stable hue. Swap this when adding a
     * new theme — see [PeerColorStyle] for contrast guidelines.
     */
    val peerColors: PeerColorStyle,
)

private val DayInk = Color(0xFF141414)
private val NightInk = Color(0xFFF2EFEA)

val LightBitchatPalette = BitchatPalette(
    isDark = false,
    paper = Color(0xFFF4F2EE),
    card = Color(0xFFFFFFFF),
    sunken = Color(0xFFEBE7DF),
    hairline = Color(0xFFE2DED6),
    ink = DayInk,
    onInk = Color(0xFFF4F2EE),
    inkMuted = Color(0xFF5C5850),
    inkFaint = Color(0xFF8A867E),
    accentGreen = Color(0xFF1F8A3D),
    accentOrange = Color(0xFFC2570C),
    accentPurple = Color(0xFF8A4FC4),
    accentRed = Color(0xFFD4380D),
    shadow = Color(0xFF141414),
    inputOutline = Color(0xFFE2DED6),
    inputOutlineFocused = Color(0xFFC9C4BA),
    inputSurface = Color(0xFFFFFFFF),
    inputSurfaceFocused = Color(0xFFFFFFFF),
    inputButton = Color(0xFFEBE7DF),
    textTertiary = Color(0xFF8A867E),
    peerColors = PeerColorStyle.Light,
)

val DarkBitchatPalette = BitchatPalette(
    isDark = true,
    paper = Color(0xFF121110),
    card = Color(0xFF1D1C1A),
    sunken = Color(0xFF282623),
    hairline = Color(0xFF2E2B28),
    ink = NightInk,
    onInk = Color(0xFF141414),
    inkMuted = Color(0xFFB5B0A8),
    inkFaint = Color(0xFF8A857D),
    accentGreen = Color(0xFF5BC97A),
    accentOrange = Color(0xFFFF9F43),
    accentPurple = Color(0xFFC08CF2),
    accentRed = Color(0xFFFF7A59),
    shadow = Color(0xFF000000),
    inputOutline = Color(0xFF2E2B28),
    inputOutlineFocused = Color(0xFF44403B),
    inputSurface = Color(0xFF1D1C1A),
    inputSurfaceFocused = Color(0xFF22211E),
    inputButton = Color(0xFF282623),
    textTertiary = Color(0xFF8A857D),
    peerColors = PeerColorStyle.Dark,
)

val LocalBitchatPalette = staticCompositionLocalOf { DarkBitchatPalette }

/**
 * Motion tokens. Short and soft: paper does not bounce, it settles.
 */
object BitchatMotion {
    /** Icon tints, text colors, small fills. */
    const val QUICK_MS = 120

    /** Tab indicators, pill growth, chip reveals. */
    const val STANDARD_MS = 180

    /** Sheet-level fades and scroll-driven top bars. */
    const val EMPHASIZED_MS = 240
}
