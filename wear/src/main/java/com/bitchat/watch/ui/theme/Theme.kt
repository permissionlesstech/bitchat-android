package com.bitchat.watch.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme

/**
 * The phone's "Polished" dark scheme mapped onto Wear Material roles: a graphite canvas,
 * surfaces separated by fill rather than outlines, and bitchat green as the one brand accent.
 * Wear buttons and cards fill with [ColorScheme.surfaceContainer]; bubbles, fields and chips sit
 * one step up on [ColorScheme.surfaceContainerHigh].
 */
val BitchatWearColorScheme = ColorScheme(
    primary = Color(0xFF32D74B),
    primaryDim = Color(0xFF28B33E),
    onPrimary = Color(0xFF04140A),
    primaryContainer = Color(0xFF173A20),
    onPrimaryContainer = Color(0xFFB8F5C1),
    secondary = Color(0xFF5AC8FA),
    onSecondary = Color(0xFF021520),
    secondaryContainer = Color(0xFF12303D),
    onSecondaryContainer = Color(0xFFC4ECFD),
    tertiary = Color(0xFFFF9F0A),
    onTertiary = Color(0xFF1C0F00),
    tertiaryContainer = Color(0xFF3D2A0C),
    onTertiaryContainer = Color(0xFFFFDDB0),
    background = Color(0xFF0B0D0C),
    onBackground = Color(0xFFF2F4F3),
    surfaceContainerLow = Color(0xFF111412),
    surfaceContainer = Color(0xFF161A18),
    surfaceContainerHigh = Color(0xFF1C201E),
    onSurface = Color(0xFFF2F4F3),
    onSurfaceVariant = Color(0xFF8F9A93),
    outline = Color(0xFF3A403C),
    outlineVariant = Color(0xFF222725),
    error = Color(0xFFFF453A),
    onError = Color(0xFF1F0402),
    errorContainer = Color(0xFF3D1512),
    onErrorContainer = Color(0xFFFFC9C4),
)

@Composable
fun BitchatWearTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalBitchatPalette provides DarkBitchatPalette) {
        MaterialTheme(
            colorScheme = BitchatWearColorScheme,
            typography = BitchatWearTypography,
            content = content
        )
    }
}
