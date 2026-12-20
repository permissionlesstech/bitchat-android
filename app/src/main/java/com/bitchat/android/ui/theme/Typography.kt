package com.bitchat.android.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// Base font size for consistent scaling across the app
internal const val BASE_FONT_SIZE = com.bitchat.android.util.AppConstants.UI.BASE_FONT_SIZE_SP

/**
 * Message body style. The generous leading (1.33x) gives the chat surface its readable
 * rhythm; without an explicit lineHeight, Compose falls back to the font's own metrics and lines
 * sit too tightly for long paragraphs.
 */
val MessageBodyTextStyle = ChatVisualTokens.MessageBodyStyle

/** Sender label above a message group. Single line, never wraps. */
val MessageSenderTextStyle = ChatVisualTokens.SenderStyle

private fun sans(size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0) = TextStyle(
    fontFamily = BitchatFontFamily,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.em,
)

/**
 * The type scale from docs/ui-design-system.md: the system sans for every role. Geist Mono
 * ([BitchatMonoFontFamily]) is applied explicitly where text is data, never through this scale.
 */
val Typography = Typography(
    displayLarge = sans(48, 56, FontWeight.Bold, -0.02),
    displayMedium = sans(40, 48, FontWeight.Bold, -0.02),
    displaySmall = sans(36, 44, FontWeight.Bold, -0.02),
    headlineLarge = sans(30, 36, FontWeight.Bold, -0.02),
    headlineMedium = sans(26, 32, FontWeight.SemiBold, -0.015),
    headlineSmall = sans(22, 28, FontWeight.SemiBold, -0.01),
    titleLarge = sans(20, 26, FontWeight.SemiBold, -0.01),
    titleMedium = sans(17, 22, FontWeight.SemiBold, -0.005),
    titleSmall = sans(15, 20, FontWeight.SemiBold),
    bodyLarge = sans(16, 22, FontWeight.Normal),
    bodyMedium = sans(15, 20, FontWeight.Normal),
    bodySmall = sans(13, 18, FontWeight.Normal),
    labelLarge = sans(15, 20, FontWeight.SemiBold),
    labelMedium = sans(13, 16, FontWeight.SemiBold),
    labelSmall = sans(11, 14, FontWeight.Medium, 0.01),
)
