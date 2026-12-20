package com.bitchat.watch.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Colours the Wear Material scheme has no role for, matching the phone's `BitchatPalette`
 * (dark values). Surfaces are separated by fill, so there are no outline tokens.
 */
@Immutable
data class BitchatPalette(
    /** Text fields at rest and while focused (one fill step brighter). */
    val inputSurface: Color,
    val inputSurfaceFocused: Color,
    /** Round tonal buttons: keyboard, dictation, the recording ring's track. */
    val inputButton: Color,
    /** Pressed / selected fills and chips on top of a card. */
    val surfaceHighest: Color,
    val textTertiary: Color,
    val bubbleOwn: Color,
    val onBubbleOwn: Color,
    val bubbleOther: Color,
    val link: Color,
    val accentOrange: Color,
    val accentPurple: Color,
    val peerColors: PeerColorStyle,
)

val DarkBitchatPalette = BitchatPalette(
    inputSurface = Color(0xFF1C201E),
    inputSurfaceFocused = Color(0xFF262B28),
    inputButton = Color(0xFF262B28),
    surfaceHighest = Color(0xFF262B28),
    textTertiary = Color(0xFF66716A),
    bubbleOwn = Color(0xFF32D74B),
    onBubbleOwn = Color(0xFF04140A),
    bubbleOther = Color(0xFF1C201E),
    link = Color(0xFF5AC8FA),
    accentOrange = Color(0xFFFF9F0A),
    accentPurple = Color(0xFFBF5AF2),
    peerColors = PeerColorStyle.Dark,
)

val LocalBitchatPalette = staticCompositionLocalOf { DarkBitchatPalette }

object BitchatMotion {
    const val QUICK_MS = 120
    const val STANDARD_MS = 180
    const val EMPHASIZED_MS = 240
}
