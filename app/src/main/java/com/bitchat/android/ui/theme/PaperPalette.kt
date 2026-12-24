package com.bitchat.android.ui.theme

import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.bitchat.android.model.PeerIdentity

/**
 * Colour tokens for the Android phone client across its four themes:
 * [LightPaperPalette], [DarkPaperPalette], [LightMatrixPalette], and [DarkMatrixPalette].
 *
 * Kept separate from `:core:designsystem`'s cross-platform [BitchatPalette] so the Wear OS client
 * keeps its true-black OLED palette without inheriting or overriding phone-only tokens.
 *
 * Every accent, action, and self-bubble fill carries an explicit paired foreground so buttons,
 * chat bubbles, swipe actions, and badges stay WCAG AA legible in all four palettes.
 */
@Immutable
data class PaperPalette(
    /** True for dark variants; drives system bar icon contrast and dark-mode overlays. */
    val isDark: Boolean,
    /**
     * True when cards should draw a 1dp [hairline] border to detach cleanly from [paper]
     * (all dark palettes, plus [LightMatrixPalette] where tinted cards sit on pure white).
     */
    val useCardHairline: Boolean,

    // MARK: - Paper surfaces
    /** The page itself: warm off-white/charcoal in Paper, pure white/OLED black in Matrix. */
    val paper: Color,
    /** A card sitting on the page: other people's bubbles, grouped rows, sheets' content blocks. */
    val card: Color,
    /** A recessed well inside a card: inline chips, input wells, quoted blocks, file glyphs. */
    val sunken: Color,
    /** One-pixel rules and card outlines. */
    val hairline: Color,

    // MARK: - Ink
    /** Primary text and neutral high-contrast foreground. */
    val ink: Color,
    /** Text and glyphs drawn on [ink]. */
    val onInk: Color,
    /** Secondary text: subtitles, quotes, body copy in explanations. */
    val inkMuted: Color,
    /** Tertiary text: mono labels, timestamps, placeholders. Meets WCAG AA on paper, card, and sunken. */
    val inkFaint: Color,

    // MARK: - Semantic action & self-bubble tokens
    /** Primary interactive fills: primary buttons, composer send/cursor, active switches/chips/radios, brand mark. */
    val action: Color,
    /** Foreground drawn on [action]. */
    val onAction: Color,
    /** Fill of the user's own chat bubbles and own reaction chips. */
    val selfBubble: Color,
    /** Foreground drawn on [selfBubble]. */
    val onSelfBubble: Color,

    // MARK: - Segmented controls, composer & section headers
    /** Recessed track behind segmented controls. */
    val segmentedTrack: Color,
    /** Lifted active thumb inside a segmented control. */
    val segmentedThumb: Color,
    /** Foreground label on [segmentedThumb]. */
    val onSegmentedThumb: Color,
    /** Fill of the floating message composer pill. */
    val composerSurface: Color,
    /** Resting border of the floating message composer pill. */
    val composerBorder: Color,
    /** Color of uppercase mono section headers (`inkFaint` in Paper, `accentGreen` in Matrix). */
    val sectionLabel: Color,

    // MARK: - Accents & paired foregrounds
    /**
     * It is working, or it worked: online, connected, delivered, verified, sharing live. Never
     * decoration or a link; those are [link], [action] or [instrument].
     */
    val accentGreen: Color,
    val onAccentGreen: Color,
    /** Self, mentions targeting you, unread DMs. */
    val accentOrange: Color,
    val onAccentOrange: Color,
    /** Nostr reachability and bridge transport. */
    val accentPurple: Color,
    val onAccentPurple: Color,
    /** Failures and destructive actions. */
    val accentRed: Color,
    val onAccentRed: Color,
    /** Something in text or on a card that opens when tapped: blue ink in Paper, green in Matrix. */
    val link: Color,

    // MARK: - Instruments
    /** Radar beams, rings and bearings: grey ink in Paper, phosphor in Matrix. */
    val instrument: Color,
    /**
     * True when the walkie-talkie is drawn as flat stationery (Paper). Otherwise it is lit
     * hardware with scanlines, glass chips and a glow (Matrix).
     */
    val flatInstruments: Boolean,

    /** Shadow tint for elevated cards in light variants. */
    val shadow: Color,

    // MARK: - Deterministic peer colors
    val peerColors: PeerColorStyle,
) {
    /** Projects the shared subset into `:core:designsystem`'s [BitchatPalette] for shared helpers. */
    internal fun toLegacyPalette(): BitchatPalette = BitchatPalette(
        inputOutline = composerBorder,
        inputOutlineFocused = if (isDark) action.copy(alpha = 0.55f) else action.copy(alpha = 0.45f),
        inputSurface = composerSurface,
        inputSurfaceFocused = composerSurface,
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
    useCardHairline = false,
    paper = Color(0xFFF4F2EE),
    card = Color(0xFFFFFFFF),
    sunken = Color(0xFFEBE7DF),
    hairline = Color(0xFFE2DED6),
    ink = DayInk,
    onInk = Color(0xFFF4F2EE),
    inkMuted = Color(0xFF5C5850),
    inkFaint = Color(0xFF6B6760),
    action = DayInk,
    onAction = Color(0xFFF4F2EE),
    selfBubble = DayInk,
    onSelfBubble = Color(0xFFF4F2EE),
    segmentedTrack = Color(0xFFEBE7DF),
    segmentedThumb = Color(0xFFFFFFFF),
    onSegmentedThumb = DayInk,
    composerSurface = Color(0xFFFFFFFF),
    composerBorder = Color(0xFFE2DED6),
    sectionLabel = Color(0xFF6B6760),
    accentGreen = Color(0xFF2F7A45),
    onAccentGreen = Color.White,
    accentOrange = Color(0xFFB54E08),
    onAccentOrange = Color.White,
    accentPurple = Color(0xFF83407E),
    onAccentPurple = Color.White,
    accentRed = Color(0xFFB3261E),
    onAccentRed = Color.White,
    link = Color(0xFF2A549E),
    instrument = Color(0xFF6B6760),
    flatInstruments = true,
    shadow = Color(0xFF141414),
    peerColors = PeerColorStyle(saturation = 0.62f, value = 0.55f),
)

val DarkPaperPalette = PaperPalette(
    isDark = true,
    useCardHairline = true,
    paper = Color(0xFF121110),
    card = Color(0xFF1D1C1A),
    sunken = Color(0xFF282623),
    hairline = Color(0xFF2E2B28),
    ink = NightInk,
    onInk = Color(0xFF141414),
    inkMuted = Color(0xFFB5B0A8),
    inkFaint = Color(0xFF969188),
    action = NightInk,
    onAction = Color(0xFF141414),
    selfBubble = NightInk,
    onSelfBubble = Color(0xFF141414),
    segmentedTrack = Color(0xFF171614),
    segmentedThumb = Color(0xFF34312D),
    onSegmentedThumb = NightInk,
    composerSurface = Color(0xFF1D1C1A),
    composerBorder = Color(0xFF2E2B28),
    sectionLabel = Color(0xFF969188),
    accentGreen = Color(0xFF7DC493),
    onAccentGreen = Color(0xFF0B1F10),
    accentOrange = Color(0xFFE9A45B),
    onAccentOrange = Color(0xFF141414),
    accentPurple = Color(0xFFD69BD0),
    onAccentPurple = Color(0xFF141414),
    accentRed = Color(0xFFF0806E),
    onAccentRed = Color(0xFF141414),
    link = Color(0xFF93B4E8),
    instrument = Color(0xFF969188),
    flatInstruments = true,
    shadow = Color(0xFF000000),
    peerColors = PeerColorStyle(saturation = 0.45f, value = 0.85f),
)

val LightMatrixPalette = PaperPalette(
    isDark = false,
    useCardHairline = true,
    paper = Color(0xFFFFFFFF),
    card = Color(0xFFF2F6F2),
    sunken = Color(0xFFE7EDE7),
    hairline = Color(0xFFD5E0D5),
    ink = Color(0xFF131A13),
    onInk = Color(0xFFFFFFFF),
    inkMuted = Color(0xFF4C574C),
    inkFaint = Color(0xFF616E61),
    action = Color(0xFF197E35),
    onAction = Color(0xFFFFFFFF),
    selfBubble = Color(0xFF197E35),
    onSelfBubble = Color(0xFFFFFFFF),
    segmentedTrack = Color(0xFFE7EDE7),
    segmentedThumb = Color(0xFFFFFFFF),
    onSegmentedThumb = Color(0xFF14692C),
    composerSurface = Color(0xFFFAFAFA),
    composerBorder = Color(0xFFCBD6CB),
    sectionLabel = Color(0xFF197E35),
    accentGreen = Color(0xFF197E35),
    onAccentGreen = Color(0xFFFFFFFF),
    accentOrange = Color(0xFFB85000),
    onAccentOrange = Color(0xFFFFFFFF),
    accentPurple = Color(0xFF7E3AF2),
    onAccentPurple = Color(0xFFFFFFFF),
    accentRed = Color(0xFFD70015),
    onAccentRed = Color(0xFFFFFFFF),
    link = Color(0xFF197E35),
    instrument = Color(0xFF197E35),
    flatInstruments = false,
    shadow = Color(0xFF131A13),
    peerColors = PeerColorStyle(saturation = 0.62f, value = 0.55f),
)

val DarkMatrixPalette = PaperPalette(
    isDark = true,
    useCardHairline = true,
    paper = Color(0xFF000000),
    card = Color(0xFF0E150E),
    sunken = Color(0xFF182118),
    hairline = Color(0xFF263626),
    ink = Color(0xFFF5F5F5),
    onInk = Color(0xFF000000),
    inkMuted = Color(0xFF9AA69A),
    inkFaint = Color(0xFF7E8E7E),
    action = Color(0xFF32D74B),
    onAction = Color(0xFF000000),
    selfBubble = Color(0xFF32D74B),
    onSelfBubble = Color(0xFF000000),
    segmentedTrack = Color(0xFF080C08),
    segmentedThumb = Color(0xFF163D1D),
    onSegmentedThumb = Color(0xFFB8F5C1),
    composerSurface = Color(0xFF0B0B0B),
    composerBorder = Color(0xFF2C392E),
    sectionLabel = Color(0xFF32D74B),
    accentGreen = Color(0xFF32D74B),
    onAccentGreen = Color(0xFF000000),
    accentOrange = Color(0xFFFF9F0A),
    onAccentOrange = Color(0xFF000000),
    accentPurple = Color(0xFFBF5AF2),
    onAccentPurple = Color(0xFF000000),
    accentRed = Color(0xFFFF453A),
    onAccentRed = Color(0xFF000000),
    link = Color(0xFF32D74B),
    instrument = Color(0xFF32D74B),
    flatInstruments = false,
    shadow = Color(0xFF000000),
    peerColors = PeerColorStyle(saturation = 0.45f, value = 0.85f),
)

/** Selects the palette for a brightness and [ChatUiMode] style pair. */
fun paperPaletteFor(darkTheme: Boolean, mode: ChatUiMode): PaperPalette = when (mode) {
    ChatUiMode.Paper -> if (darkTheme) DarkPaperPalette else LightPaperPalette
    ChatUiMode.Matrix -> if (darkTheme) DarkMatrixPalette else LightMatrixPalette
}

val LocalPaperPalette = staticCompositionLocalOf { DarkPaperPalette }

/** Convenience overload for phone callers holding a [PaperPalette]. */
fun colorForPeer(identity: PeerIdentity, palette: PaperPalette): Color =
    colorForPeer(identity, palette.peerColors)

/**
 * What fills the red SOS button while it is held. It moves the red away from the label's color,
 * so the label gets easier to read rather than harder.
 */
internal val PaperPalette.sosHoldFill: Color
    get() = (if (onAccentRed.luminance() < 0.5f) Color.White else Color.Black).copy(alpha = 0.28f)
