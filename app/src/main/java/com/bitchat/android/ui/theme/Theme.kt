package com.bitchat.android.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

// Standard UI semantics live in Material so stock components and custom Bitchat composables
// share one source of truth. LocalBitchatPalette below only supplies app-specific extra colors.
//
// Soft Paper: `primary` is ink, not a hue. Buttons, switches, progress and the cursor are drawn
// in the same ink as the text, so the interface reads as two tones; the green accent lives in
// `secondary` and in the palette, reserved for links and "it worked".
internal val DarkBitchatColorScheme = darkColorScheme(
    primary = DarkPaperPalette.ink,
    onPrimary = DarkPaperPalette.onInk,
    primaryContainer = Color(0xFF2E2B28),
    onPrimaryContainer = DarkPaperPalette.ink,
    secondary = DarkPaperPalette.accentGreen,
    onSecondary = DarkPaperPalette.onAccentGreen,
    secondaryContainer = Color(0xFF1E3A25),
    onSecondaryContainer = Color(0xFFC6EFD0),
    tertiary = DarkPaperPalette.accentOrange,
    onTertiary = DarkPaperPalette.onAccentOrange,
    tertiaryContainer = Color(0xFF3A2614),
    onTertiaryContainer = Color(0xFFFFD9BC),
    background = DarkPaperPalette.paper,
    onBackground = DarkPaperPalette.ink,
    surface = DarkPaperPalette.paper,
    onSurface = DarkPaperPalette.ink,
    surfaceVariant = DarkPaperPalette.sunken,
    onSurfaceVariant = DarkPaperPalette.inkMuted,
    surfaceContainerLowest = Color(0xFF0E0D0C),
    surfaceContainerLow = Color(0xFF181715),
    surfaceContainer = DarkPaperPalette.card,
    surfaceContainerHigh = Color(0xFF22211E),
    surfaceContainerHighest = DarkPaperPalette.sunken,
    surfaceBright = Color(0xFF2A2825),
    surfaceDim = DarkPaperPalette.paper,
    inverseSurface = LightPaperPalette.paper,
    inverseOnSurface = LightPaperPalette.ink,
    inversePrimary = LightPaperPalette.ink,
    outline = Color(0xFF44403B),
    outlineVariant = DarkPaperPalette.hairline,
    scrim = Color(0xFF000000),
    error = DarkPaperPalette.accentRed,
    onError = DarkPaperPalette.onAccentRed,
    errorContainer = Color(0xFF3D1A10),
    onErrorContainer = Color(0xFFFFD6C9),
)

internal val LightBitchatColorScheme = lightColorScheme(
    primary = LightPaperPalette.ink,
    onPrimary = LightPaperPalette.onInk,
    primaryContainer = LightPaperPalette.sunken,
    onPrimaryContainer = LightPaperPalette.ink,
    secondary = LightPaperPalette.accentGreen,
    onSecondary = LightPaperPalette.onAccentGreen,
    secondaryContainer = Color(0xFFDCEFDF),
    onSecondaryContainer = Color(0xFF0F4A20),
    tertiary = LightPaperPalette.accentOrange,
    onTertiary = LightPaperPalette.onAccentOrange,
    tertiaryContainer = Color(0xFFFBE4D2),
    onTertiaryContainer = Color(0xFF4A2004),
    background = LightPaperPalette.paper,
    onBackground = LightPaperPalette.ink,
    surface = LightPaperPalette.paper,
    onSurface = LightPaperPalette.ink,
    surfaceVariant = LightPaperPalette.sunken,
    onSurfaceVariant = LightPaperPalette.inkMuted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8F6F2),
    surfaceContainer = LightPaperPalette.card,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = LightPaperPalette.sunken,
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFE9E6E0),
    inverseSurface = LightPaperPalette.ink,
    inverseOnSurface = LightPaperPalette.paper,
    inversePrimary = DarkPaperPalette.ink,
    outline = Color(0xFFC9C4BA),
    outlineVariant = LightPaperPalette.hairline,
    scrim = Color(0xFF141414),
    error = LightPaperPalette.accentRed,
    onError = LightPaperPalette.onAccentRed,
    errorContainer = Color(0xFFFBE3DA),
    onErrorContainer = Color(0xFF5A1604),
)

@Composable
fun BitchatTheme(
    darkTheme: Boolean? = null,
    content: @Composable () -> Unit
) {
    // App-level override from ThemePreferenceManager
    val themePref by ThemePreferenceManager.themeFlow.collectAsState(initial = ThemePreference.System)
    val shouldUseDark = when (darkTheme) {
        true -> true
        false -> false
        null -> when (themePref) {
            ThemePreference.Dark -> true
            ThemePreference.Light -> false
            ThemePreference.System -> isSystemInDarkTheme()
        }
    }

    val colorScheme = if (shouldUseDark) DarkBitchatColorScheme else LightBitchatColorScheme
    val paperPalette = if (shouldUseDark) DarkPaperPalette else LightPaperPalette

    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.window?.let { window ->
            // WindowCompat preserves edge-to-edge layout flags on API < 30 while keeping
            // status and navigation bar icon contrast synced to the in-app theme (#631).
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !shouldUseDark
            controller.isAppearanceLightNavigationBars = !shouldUseDark
            @Suppress("DEPRECATION")
            window.navigationBarColor = colorScheme.background.toArgb()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    CompositionLocalProvider(
        LocalPaperPalette provides paperPalette,
        LocalBitchatPalette provides paperPalette.toLegacyPalette(),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
