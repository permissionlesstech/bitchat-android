package com.bitchat.android.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R

/**
 * The bundled Geist Mono family used throughout the app.
 *
 * Keeping the fonts in the APK preserves offline behavior and guarantees that the design-spec
 * metrics do not depend on which monospace family a device happens to provide.
 */
/**
 * Reading face for Soft Paper: the platform sans. Declared beside [BitchatFontFamily] so the
 * chat tokens never depend on Typography.kt's initialisation order.
 */
val PaperSansFamily: FontFamily = FontFamily.Default

internal val BitchatFontFamily = FontFamily(
    Font(R.font.geist_mono_regular, FontWeight.Normal),
    Font(R.font.geist_mono_medium, FontWeight.Medium),
    Font(R.font.geist_mono_semibold, FontWeight.SemiBold),
    Font(R.font.geist_mono_bold, FontWeight.Bold),
)

/** Exact typography, spacing, and opacity values exported for the chat transcript. */
internal object ChatVisualTokens {
    val MessageBodyFontSize: TextUnit = 15.sp
    val MessageBodyLineHeight: TextUnit = 21.sp
    val SenderFontSize: TextUnit = 13.sp
    val SenderLineHeight: TextUnit = 16.sp

    /** The Matrix (text-only) transcript keeps the original mono metrics. */
    val MatrixBodyFontSize: TextUnit = 14.sp
    val MatrixBodyLineHeight: TextUnit = 20.sp
    val SystemActionFontSize: TextUnit = 12.sp
    val SystemActionLineHeight: TextUnit = 16.sp
    val SystemTimeFontSize: TextUnit = 10.sp

    val MessageItemSpacing: Dp = 8.dp
    val SenderTopPadding: Dp = 8.dp
    val SenderToBodySpacing: Dp = 4.dp

    /** Soft Paper: cards of one run sit close; a new speaker or run gets air above it. */
    val PaperGroupedSpacing: Dp = 3.dp
    val PaperNewRunSpacing: Dp = 14.dp

    // MARK: - Bubble geometry (ChatUiMode.Bubbles, the Soft Paper transcript)

    /** Corner on every free corner of a message card. */
    val BubbleCornerRadius: Dp = 22.dp

    /**
     * Corner on the speaker's side where two cards of one run meet, so a run reads as one
     * stacked paper object instead of separate tails.
     */
    val BubbleTailRadius: Dp = 8.dp

    /** Padding inside a bubble, around the text. */
    val BubblePaddingHorizontal: Dp = 15.dp
    val BubblePaddingVertical: Dp = 10.dp

    /** Horizontal inset of the whole transcript from the screen edges. */
    val TranscriptHorizontalPadding: Dp = 14.dp

    /** A bubble never grows past this fraction of the list width, so long lines still wrap. */
    const val BubbleMaxWidthFraction: Float = 0.80f

    /**
     * Author-colour wash inside a bubble. Matches the mention-chip treatment so a tinted
     * bubble stays legible on both the near-black and near-white chat surfaces.
     */
    const val BubbleBackgroundAlpha: Float = 0.18f

    /** Author-colour hairline around a bubble; stronger than the fill so the shape reads. */
    const val BubbleBorderAlpha: Float = 0.38f

    const val SenderSuffixAlpha: Float = 0.60f
    const val HighlightAlpha: Float = 0.20f
    const val MutedTextAlpha: Float = 0.50f

    val MessageBodyStyle = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = MessageBodyFontSize,
        lineHeight = MessageBodyLineHeight,
    )

    /** Body of the Matrix transcript: the original terminal look. */
    val MatrixBodyStyle = TextStyle(
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = MatrixBodyFontSize,
        lineHeight = MatrixBodyLineHeight,
    )

    val SenderStyle = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = SenderFontSize,
        lineHeight = SenderLineHeight,
    )

    val SystemActionStyle = TextStyle(
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = SystemActionFontSize,
        lineHeight = SystemActionLineHeight,
    )
}
