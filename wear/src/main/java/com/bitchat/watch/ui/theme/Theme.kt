package com.bitchat.watch.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import com.bitchat.android.ui.theme.DarkBitchatPalette
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PeerColorStyle

val BitchatWearColorScheme = ColorScheme(
    primary = Color(0xFF32D74B),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF163D1D),
    onPrimaryContainer = Color(0xFFB8F5C1),
    secondary = Color(0xFF0A84FF),
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF082E54),
    onSecondaryContainer = Color(0xFFC2E0FF),
    tertiary = Color(0xFFFF9F0A),
    onTertiary = Color.Black,
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F5),
    surfaceContainer = Color(0xFF0E150E),
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainerHigh = Color(0xFF182118),
    onSurface = Color(0xFFF5F5F5),
    onSurfaceVariant = Color(0xFF9AA69A),
    outline = Color(0xFF2A3A2A),
    outlineVariant = Color(0xFF1C271C),
    error = Color(0xFFFF453A),
    onError = Color.Black,
)

/**
 * The watch keeps its own true-black OLED look. The shared [DarkBitchatPalette] carries the
 * phone's Soft Paper night tones (warm charcoal), so the watch pins the values it was designed
 * with rather than inheriting a phone redesign.
 */
private val WearBitchatPalette = DarkBitchatPalette.copy(
    inputOutline = Color(0xFF333635),
    inputOutlineFocused = Color(0xFF5A605D),
    inputSurface = Color(0xFF0B0B0B),
    inputSurfaceFocused = Color(0xFF151515),
    inputButton = Color(0xFF1E1E1E),
    textTertiary = Color(0xFF6B776B),
    accentOrange = Color(0xFFFF9F0A),
    accentPurple = Color(0xFFBF5AF2),
    peerColors = PeerColorStyle(saturation = 0.55f, value = 0.82f),
)

@Composable
fun BitchatWearTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalBitchatPalette provides WearBitchatPalette) {
        MaterialTheme(
            colorScheme = BitchatWearColorScheme,
            typography = BitchatWearTypography,
            content = content
        )
    }
}
