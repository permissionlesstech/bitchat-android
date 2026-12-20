package com.bitchat.android.ui.theme

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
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

// Standard UI semantics live in Material so stock components and custom Bitchat composables
// share one source of truth. LocalBitchatPalette below only supplies app-specific extra colors.
//
// Soft Paper: `primary` is ink, not a hue. Buttons, switches, progress and the cursor are drawn
// in the same ink as the text, so the interface reads as two tones; the green accent lives in
// `secondary` and in the palette, reserved for links and "it worked".
internal val DarkBitchatColorScheme = darkColorScheme(
    primary = DarkBitchatPalette.ink,
    onPrimary = DarkBitchatPalette.onInk,
    primaryContainer = Color(0xFF2E2B28),
    onPrimaryContainer = DarkBitchatPalette.ink,
    secondary = DarkBitchatPalette.accentGreen,
    onSecondary = Color(0xFF0B1F10),
    secondaryContainer = Color(0xFF1E3A25),
    onSecondaryContainer = Color(0xFFC6EFD0),
    tertiary = DarkBitchatPalette.accentOrange,
    onTertiary = Color(0xFF1F1004),
    tertiaryContainer = Color(0xFF3A2614),
    onTertiaryContainer = Color(0xFFFFD9BC),
    background = DarkBitchatPalette.paper,
    onBackground = DarkBitchatPalette.ink,
    surface = DarkBitchatPalette.paper,
    onSurface = DarkBitchatPalette.ink,
    surfaceVariant = DarkBitchatPalette.sunken,
    onSurfaceVariant = DarkBitchatPalette.inkMuted,
    surfaceContainerLowest = Color(0xFF0E0D0C),
    surfaceContainerLow = Color(0xFF181715),
    surfaceContainer = DarkBitchatPalette.card,
    surfaceContainerHigh = Color(0xFF22211E),
    surfaceContainerHighest = DarkBitchatPalette.sunken,
    surfaceBright = Color(0xFF2A2825),
    surfaceDim = DarkBitchatPalette.paper,
    inverseSurface = LightBitchatPalette.paper,
    inverseOnSurface = LightBitchatPalette.ink,
    inversePrimary = LightBitchatPalette.ink,
    outline = Color(0xFF44403B),
    outlineVariant = DarkBitchatPalette.hairline,
    scrim = Color(0xFF000000),
    error = DarkBitchatPalette.accentRed,
    onError = Color(0xFF1F0A04),
    errorContainer = Color(0xFF3D1A10),
    onErrorContainer = Color(0xFFFFD6C9),
)

internal val LightBitchatColorScheme = lightColorScheme(
    primary = LightBitchatPalette.ink,
    onPrimary = LightBitchatPalette.onInk,
    primaryContainer = LightBitchatPalette.sunken,
    onPrimaryContainer = LightBitchatPalette.ink,
    secondary = LightBitchatPalette.accentGreen,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCEFDF),
    onSecondaryContainer = Color(0xFF0F4A20),
    tertiary = LightBitchatPalette.accentOrange,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFBE4D2),
    onTertiaryContainer = Color(0xFF4A2004),
    background = LightBitchatPalette.paper,
    onBackground = LightBitchatPalette.ink,
    surface = LightBitchatPalette.paper,
    onSurface = LightBitchatPalette.ink,
    surfaceVariant = LightBitchatPalette.sunken,
    onSurfaceVariant = LightBitchatPalette.inkMuted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF8F6F2),
    surfaceContainer = LightBitchatPalette.card,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = LightBitchatPalette.sunken,
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFE9E6E0),
    inverseSurface = LightBitchatPalette.ink,
    inverseOnSurface = LightBitchatPalette.paper,
    inversePrimary = DarkBitchatPalette.ink,
    outline = Color(0xFFC9C4BA),
    outlineVariant = LightBitchatPalette.hairline,
    scrim = Color(0xFF141414),
    error = LightBitchatPalette.accentRed,
    onError = Color.White,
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
    val palette = if (shouldUseDark) DarkBitchatPalette else LightBitchatPalette

    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.window?.let { window ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Light theme paints a light nav bar (#631): without LIGHT_NAVIGATION_BARS
                // the system keeps light button icons and they vanish into the bar.
                val lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(
                    if (!shouldUseDark) lightBars else 0,
                    lightBars
                )
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = if (!shouldUseDark) {
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                        View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                } else 0
            }
            window.navigationBarColor = colorScheme.background.toArgb()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    CompositionLocalProvider(LocalBitchatPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
