package com.bitchat.android.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Bitchat-specific color tokens that do not have a faithful Material 3 semantic role.
 *
 * Standard backgrounds, surfaces, text, outlines, primary/secondary accents, and errors belong
 * to [androidx.compose.material3.MaterialTheme.colorScheme]. Keeping only the extra app semantics
 * here lets Material components inherit correct defaults without losing Bitchat's identity.
 * See docs/ui-design-system.md for where each token is used.
 */
@Immutable
data class BitchatPalette(
    // MARK: - Form controls
    /** Resting border for text inputs that still draw one (most fields are borderless fills). */
    val inputOutline: Color,
    /** Border for a focused text input. */
    val inputOutlineFocused: Color,
    /** Fill for text inputs: the composer pill and every sheet field. */
    val inputSurface: Color,
    /** Fill for a focused text input. A barely perceptible lift. */
    val inputSurfaceFocused: Color,
    /** Resting disc behind circular icon buttons (composer attach, sheet close). */
    val inputButton: Color,

    // MARK: - Grouped layouts
    /** Background of sheets and settings pages, behind grouped cards. */
    val groupedBackground: Color,
    /** Grouped card fill. */
    val card: Color,
    /** Hairline between rows inside a grouped card. */
    val cardDivider: Color,

    // MARK: - Chat bubbles
    /** Fill of the current user's bubbles. */
    val bubbleOwn: Color,
    /** Text and glyphs on [bubbleOwn]. */
    val onBubbleOwn: Color,
    /** Secondary text (time, receipts) on [bubbleOwn]. */
    val onBubbleOwnMuted: Color,
    /** Fill of everyone else's bubbles. */
    val bubbleOther: Color,
    /** Secondary text (time) on [bubbleOther]. */
    val onBubbleOtherMuted: Color,
    /** Fill of the frosted pill that carries a timestamp over photos. */
    val mediaScrim: Color,

    // MARK: - Extra semantics
    /** Timestamps, placeholders, section labels, disabled states. */
    val textTertiary: Color,
    /** URLs inside message text. */
    val link: Color,
    /** Self, mentions targeting you, unread DMs. */
    val accentOrange: Color,
    /** Nostr reachability. */
    val accentPurple: Color,
    /** Ecash card gradient, start to end. */
    val ecashStart: Color,
    val ecashEnd: Color,
    /** Text on the ecash card. */
    val onEcash: Color,

    // MARK: - Deterministic peer colors
    /**
     * Saturation/value applied after deriving a peer's stable hue. Swap this when adding a
     * new theme — see [PeerColorStyle] for contrast guidelines.
     */
    val peerColors: PeerColorStyle,
)

val DarkBitchatPalette = BitchatPalette(
    inputOutline = Color(0xFF2E3431),
    inputOutlineFocused = Color(0xFF4A524D),
    inputSurface = Color(0xFF1C201E),
    inputSurfaceFocused = Color(0xFF222725),
    inputButton = Color(0xFF1C201E),
    groupedBackground = Color(0xFF0B0D0C),
    card = Color(0xFF161A18),
    cardDivider = Color(0xFF242927),
    bubbleOwn = Color(0xFF32D74B),
    onBubbleOwn = Color(0xFF04140A),
    onBubbleOwnMuted = Color(0x9904140A),
    bubbleOther = Color(0xFF1C201E),
    onBubbleOtherMuted = Color(0xFF8F9A93),
    mediaScrim = Color(0x73000000),
    textTertiary = Color(0xFF66716A),
    link = Color(0xFF5AC8FA),
    accentOrange = Color(0xFFFF9F0A),
    accentPurple = Color(0xFFBF5AF2),
    ecashStart = Color(0xFFFFE08A),
    ecashEnd = Color(0xFFFF9F0A),
    onEcash = Color(0xFF2A1A00),
    peerColors = PeerColorStyle.Dark,
)

val LightBitchatPalette = BitchatPalette(
    inputOutline = Color(0xFFD3D9D5),
    inputOutlineFocused = Color(0xFF8E9490),
    inputSurface = Color(0xFFEEF1EF),
    inputSurfaceFocused = Color(0xFFE6EAE8),
    inputButton = Color(0xFFEEF1EF),
    groupedBackground = Color(0xFFF2F4F3),
    card = Color(0xFFFFFFFF),
    cardDivider = Color(0xFFE6EAE8),
    bubbleOwn = Color(0xFF34C759),
    onBubbleOwn = Color(0xFF04140A),
    onBubbleOwnMuted = Color(0x9904140A),
    bubbleOther = Color(0xFFEEF1EF),
    onBubbleOtherMuted = Color(0xFF66716A),
    mediaScrim = Color(0x73000000),
    textTertiary = Color(0xFF8A948E),
    link = Color(0xFF0A66D6),
    accentOrange = Color(0xFFE08600),
    accentPurple = Color(0xFFAF52DE),
    ecashStart = Color(0xFFFFE08A),
    ecashEnd = Color(0xFFFF9F0A),
    onEcash = Color(0xFF2A1A00),
    peerColors = PeerColorStyle.Light,
)

val LocalBitchatPalette = staticCompositionLocalOf { DarkBitchatPalette }

/**
 * Motion tokens. The redesign leans on short, snappy transitions: long durations read as
 * sluggish on a chat surface where the user is scanning quickly.
 */
object BitchatMotion {
    /** Icon tints, text colors, small fills. */
    const val QUICK_MS = 120

    /** Tab indicators, pill growth, chip reveals. */
    const val STANDARD_MS = 180

    /** Sheet-level fades and scroll-driven top bars. */
    const val EMPHASIZED_MS = 240
}
