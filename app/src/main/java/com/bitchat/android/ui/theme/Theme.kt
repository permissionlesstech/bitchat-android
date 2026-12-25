package com.bitchat.android.ui.theme

import androidx.compose.runtime.remember
import java.util.Locale
import androidx.compose.ui.platform.LocalConfiguration
import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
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
// share one source of truth. `primary` tracks `palette.action` (ink in Paper, green in Matrix).
internal fun colorSchemeFor(palette: PaperPalette): ColorScheme = if (palette.isDark) {
    val isMatrix = palette == DarkMatrixPalette
    darkColorScheme(
        primary = palette.action,
        onPrimary = palette.onAction,
        primaryContainer = if (isMatrix) Color(0xFF163D1D) else Color(0xFF2E2B28),
        onPrimaryContainer = if (isMatrix) Color(0xFFB8F5C1) else palette.ink,
        secondary = palette.accentGreen,
        onSecondary = palette.onAccentGreen,
        secondaryContainer = if (isMatrix) Color(0xFF163D1D) else palette.sunken,
        onSecondaryContainer = if (isMatrix) Color(0xFFB8F5C1) else palette.ink,
        tertiary = palette.accentOrange,
        onTertiary = palette.onAccentOrange,
        tertiaryContainer = Color(0xFF3A2614),
        onTertiaryContainer = Color(0xFFFFD9BC),
        background = palette.paper,
        onBackground = palette.ink,
        surface = palette.paper,
        onSurface = palette.ink,
        surfaceVariant = palette.sunken,
        onSurfaceVariant = palette.inkMuted,
        surfaceContainerLowest = palette.paper,
        surfaceContainerLow = palette.composerSurface,
        surfaceContainer = palette.card,
        surfaceContainerHigh = palette.sunken,
        surfaceContainerHighest = palette.segmentedThumb,
        surfaceBright = palette.segmentedThumb,
        surfaceDim = palette.paper,
        inverseSurface = if (isMatrix) LightMatrixPalette.paper else LightPaperPalette.paper,
        inverseOnSurface = if (isMatrix) LightMatrixPalette.ink else LightPaperPalette.ink,
        inversePrimary = if (isMatrix) LightMatrixPalette.action else LightPaperPalette.action,
        outline = palette.composerBorder,
        outlineVariant = palette.hairline,
        scrim = Color(0xFF000000),
        error = palette.accentRed,
        onError = palette.onAccentRed,
        errorContainer = Color(0xFF3D1A10),
        onErrorContainer = Color(0xFFFFD6C9),
    )
} else {
    val isMatrix = palette == LightMatrixPalette
    lightColorScheme(
        primary = palette.action,
        onPrimary = palette.onAction,
        primaryContainer = palette.sunken,
        onPrimaryContainer = if (isMatrix) Color(0xFF14692C) else palette.ink,
        secondary = palette.accentGreen,
        onSecondary = palette.onAccentGreen,
        secondaryContainer = if (isMatrix) Color(0xFFD7F0DD) else palette.sunken,
        onSecondaryContainer = if (isMatrix) Color(0xFF14692C) else palette.ink,
        tertiary = palette.accentOrange,
        onTertiary = palette.onAccentOrange,
        tertiaryContainer = Color(0xFFFBE4D2),
        onTertiaryContainer = Color(0xFF4A2004),
        background = palette.paper,
        onBackground = palette.ink,
        surface = palette.paper,
        onSurface = palette.ink,
        surfaceVariant = palette.sunken,
        onSurfaceVariant = palette.inkMuted,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = palette.composerSurface,
        surfaceContainer = palette.card,
        surfaceContainerHigh = Color.White,
        surfaceContainerHighest = palette.sunken,
        surfaceBright = Color.White,
        surfaceDim = palette.sunken,
        inverseSurface = palette.ink,
        inverseOnSurface = palette.paper,
        inversePrimary = if (isMatrix) DarkMatrixPalette.action else DarkPaperPalette.action,
        outline = palette.composerBorder,
        outlineVariant = palette.hairline,
        scrim = palette.shadow,
        error = palette.accentRed,
        onError = palette.onAccentRed,
        errorContainer = Color(0xFFFBE3DA),
        onErrorContainer = Color(0xFF5A1604),
    )
}

internal val DarkBitchatColorScheme: ColorScheme = colorSchemeFor(DarkPaperPalette)
internal val LightBitchatColorScheme: ColorScheme = colorSchemeFor(LightPaperPalette)
internal val DarkMatrixColorScheme: ColorScheme = colorSchemeFor(DarkMatrixPalette)
internal val LightMatrixColorScheme: ColorScheme = colorSchemeFor(LightMatrixPalette)

@Composable
fun BitchatTheme(
    darkTheme: Boolean? = null,
    uiMode: ChatUiMode? = null,
    content: @Composable () -> Unit
) {
    // App-level overrides from ThemePreferenceManager and ChatUiModeManager
    val themePref by ThemePreferenceManager.themeFlow.collectAsState(initial = ThemePreference.System)
    val savedMode by ChatUiModeManager.modeFlow.collectAsState(initial = ChatUiMode.Paper)
    val shouldUseDark = when (darkTheme) {
        true -> true
        false -> false
        null -> when (themePref) {
            ThemePreference.Dark -> true
            ThemePreference.Light -> false
            ThemePreference.System -> isSystemInDarkTheme()
        }
    }
    val activeMode = uiMode ?: savedMode
    val paperPalette = paperPaletteFor(darkTheme = shouldUseDark, mode = activeMode)
    val colorScheme = when (activeMode) {
        ChatUiMode.Paper -> if (shouldUseDark) DarkBitchatColorScheme else LightBitchatColorScheme
        ChatUiMode.Matrix -> if (shouldUseDark) DarkMatrixColorScheme else LightMatrixColorScheme
    }

    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.window?.let { window ->
            // WindowCompat preserves edge-to-edge layout flags on API < 30 while keeping
            // status and navigation bar icon contrast synced to the in-app theme (#631).
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !shouldUseDark
            controller.isAppearanceLightNavigationBars = !shouldUseDark
            val bgArgb = colorScheme.background.toArgb()
            window.decorView.setBackgroundColor(bgArgb)
            @Suppress("DEPRECATION")
            window.navigationBarColor = bgArgb
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    val language = (LocalConfiguration.current.locales[0] ?: Locale.getDefault()).language

    CompositionLocalProvider(
        LocalPaperPalette provides paperPalette,
        LocalBitchatPalette provides paperPalette.toLegacyPalette(),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = remember(language) {
                PaperType.useLanguage(language)
                paperTypography(language)
            },
            content = content
        )
    }
}
