package com.bitchat.android.ui.theme

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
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
import androidx.compose.ui.unit.dp

// Standard UI semantics live in Material so stock components and custom Bitchat composables
// share one source of truth. LocalBitchatPalette below only supplies app-specific extra colors.
// The values implement the "Polished" design system documented in docs/ui-design-system.md:
// solid graphite surfaces separated by fill rather than outlines, one brand green, and
// neutral (untinted) greys so peer colours and the green carry all of the chroma.
internal val DarkBitchatColorScheme = darkColorScheme(
    primary = Color(0xFF32D74B),
    onPrimary = Color(0xFF04140A),
    primaryContainer = Color(0xFF173D22),
    onPrimaryContainer = Color(0xFFB8F5C1),
    inversePrimary = Color(0xFF198737),
    secondary = Color(0xFF5AC8FA),
    onSecondary = Color(0xFF001E2C),
    secondaryContainer = Color(0xFF0B3447),
    onSecondaryContainer = Color(0xFFC6EBFF),
    tertiary = DarkBitchatPalette.accentOrange,
    onTertiary = Color(0xFF2A1A00),
    tertiaryContainer = Color(0xFF3D2A07),
    onTertiaryContainer = Color(0xFFFFDDB0),
    background = Color(0xFF0B0D0C),
    onBackground = Color(0xFFF2F4F3),
    surface = Color(0xFF0B0D0C),
    onSurface = Color(0xFFF2F4F3),
    surfaceVariant = Color(0xFF1C201E),
    onSurfaceVariant = Color(0xFF8F9A93),
    surfaceTint = Color.Transparent,
    surfaceBright = Color(0xFF2B302D),
    surfaceDim = Color(0xFF0B0D0C),
    surfaceContainerLowest = Color(0xFF070908),
    surfaceContainerLow = Color(0xFF111412),
    surfaceContainer = Color(0xFF161A18),
    surfaceContainerHigh = Color(0xFF1C201E),
    surfaceContainerHighest = Color(0xFF262B28),
    inverseSurface = Color(0xFFF2F4F3),
    inverseOnSurface = Color(0xFF151917),
    outline = Color(0xFF3A413D),
    outlineVariant = Color(0xFF222725),
    error = Color(0xFFFF453A),
    onError = Color(0xFF2D0300),
    errorContainer = Color(0xFF3B1412),
    onErrorContainer = Color(0xFFFFB4AB),
    scrim = Color.Black,
)

internal val LightBitchatColorScheme = lightColorScheme(
    primary = Color(0xFF198737),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5F5DB),
    onPrimaryContainer = Color(0xFF05300F),
    inversePrimary = Color(0xFF32D74B),
    secondary = Color(0xFF0A66D6),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9E8FF),
    onSecondaryContainer = Color(0xFF00214D),
    tertiary = Color(0xFFB25E00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE4C2),
    onTertiaryContainer = Color(0xFF3A1F00),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0F1311),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F1311),
    surfaceVariant = Color(0xFFEEF1EF),
    onSurfaceVariant = Color(0xFF5E6A63),
    surfaceTint = Color.Transparent,
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFDDE2DF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F7F6),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEEF1EF),
    surfaceContainerHighest = Color(0xFFE3E8E5),
    inverseSurface = Color(0xFF1C201E),
    inverseOnSurface = Color(0xFFF2F4F3),
    outline = Color(0xFFC3CBC6),
    outlineVariant = Color(0xFFE4E8E6),
    error = Color(0xFFD70015),
    onError = Color.White,
    errorContainer = Color(0xFFFFE1DE),
    onErrorContainer = Color(0xFF5C0008),
    scrim = Color.Black,
)

/** Corner scale. Buttons and chips use full pills; see docs/ui-design-system.md. */
internal val BitchatShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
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
            shapes = BitchatShapes,
            content = content
        )
    }
}
