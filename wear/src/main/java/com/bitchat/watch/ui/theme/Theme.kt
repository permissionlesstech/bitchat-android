package com.bitchat.watch.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import com.bitchat.android.ui.theme.DarkPaperPalette
import com.bitchat.android.ui.theme.LocalPaperPalette

/** The phone's dark Paper on a true black page, which an OLED display does not light at all. */
val WearPaperPalette = DarkPaperPalette.copy(paper = Color.Black)

/** Wear Material's roles in terms of [WearPaperPalette]; `primary` is ink, as on the phone. */
val BitchatWearColorScheme: ColorScheme = with(WearPaperPalette) {
    ColorScheme(
        primary = action,
        primaryDim = inkMuted,
        primaryContainer = hairline,
        onPrimary = onAction,
        onPrimaryContainer = ink,
        secondary = accentGreen,
        secondaryDim = accentGreen,
        secondaryContainer = sunken,
        onSecondary = onAccentGreen,
        onSecondaryContainer = ink,
        tertiary = accentOrange,
        tertiaryDim = accentOrange,
        tertiaryContainer = sunken,
        onTertiary = onAccentOrange,
        onTertiaryContainer = accentOrange,
        surfaceContainerLow = segmentedTrack,
        surfaceContainer = card,
        surfaceContainerHigh = sunken,
        onSurface = ink,
        onSurfaceVariant = inkMuted,
        outline = inkFaint,
        outlineVariant = hairline,
        background = paper,
        onBackground = ink,
        error = accentRed,
        errorDim = accentRed,
        errorContainer = sunken,
        onError = onAccentRed,
        onErrorContainer = accentRed,
    )
}

@Composable
fun BitchatWearTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPaperPalette provides WearPaperPalette) {
        MaterialTheme(
            colorScheme = BitchatWearColorScheme,
            typography = BitchatWearTypography,
            content = content
        )
    }
}
