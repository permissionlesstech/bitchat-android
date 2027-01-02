package com.bitchat.android.ui.theme

import java.util.Locale
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// Base font size for consistent scaling across the app
internal const val BASE_FONT_SIZE = com.bitchat.android.util.AppConstants.UI.BASE_FONT_SIZE_SP


/** Message body style. */
val MessageBodyTextStyle = ChatVisualTokens.MessageBodyStyle

/** Sender label above a message group. Single line, never wraps. */
val MessageSenderTextStyle = ChatVisualTokens.SenderStyle

/** Languages whose script joins its letters, so any letter spacing tears words apart. */
private val JoinedScriptLanguages = setOf("ar", "fa", "ur", "pa", "hi", "ne", "bn")

/**
 * This style with letter spacing only where the app's language can take it. In joined scripts it
 * also makes a word wider than it measures, which cuts it off with an ellipsis.
 */
internal fun TextStyle.withSpacingFor(language: String): TextStyle =
    if (language in JoinedScriptLanguages) copy(letterSpacing = 0.em) else this

/** The language the app is shown in, which before Android 13 need not be the process default. */
@Volatile
private var paperTypeLanguage: String? = null

private class SpacedStyle(style: TextStyle) {
    private val spaced = style
    private val joined = style.withSpacingFor("ar")
    fun current(): TextStyle =
        if ((paperTypeLanguage ?: Locale.getDefault().language) in JoinedScriptLanguages) joined else spaced
}

/**
 * Soft Paper type roles that Material's scale has no slot for.
 */
object PaperType {
    /** Call when the language of the screen is known; null goes back to the process default. */
    internal fun useLanguage(language: String?) {
        paperTypeLanguage = language
    }

    /** Tiny uppercase mono caption: `09:16 · READ · 2 HOPS`, section headers, badges. */
    val monoLabel: TextStyle get() = monoLabelStyle.current()
    private val monoLabelStyle = SpacedStyle(TextStyle(
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.08.em,
    ))

    /** Mono label one step up, for section headers inside sheets. */
    val monoSection: TextStyle get() = monoSectionStyle.current()
    private val monoSectionStyle = SpacedStyle(TextStyle(
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.em,
    ))

    /** Machine values shown inline: fingerprints, geohashes, peer IDs, sizes. */
    val monoValue = TextStyle(
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    )

    /** Screen and sheet titles. */
    val title: TextStyle get() = titleStyle.current()
    private val titleStyle = SpacedStyle(TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.02).em,
    ))

    /** Big numbers and hero headlines (onboarding, ecash amounts). */
    val display: TextStyle get() = displayStyle.current()
    private val displayStyle = SpacedStyle(TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.03).em,
    ))
}

/**
 * Material type scale in the reading face. Components that are meant to look like data (labels,
 * timestamps, IDs) opt into [PaperType] explicitly.
 */
fun paperTypography(language: String = Locale.getDefault().language) = Typography(
    displaySmall = PaperType.display.withSpacingFor(language),
    headlineLarge = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.02).em,
    ).withSpacingFor(language),
    headlineMedium = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.02).em,
    ).withSpacingFor(language),
    headlineSmall = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.015).em,
    ).withSpacingFor(language),
    titleLarge = PaperType.title.withSpacingFor(language),
    titleMedium = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.01).em,
    ).withSpacingFor(language),
    titleSmall = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.06.em,
    ).withSpacingFor(language),
)
