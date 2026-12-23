package com.bitchat.android.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Reading face for the unified Paper/Matrix transcript: the platform sans. Declared beside the
 * chat tokens so they never depend on Typography.kt's initialisation order. The mono face,
 * [BitchatFontFamily], lives in the shared design system.
 */
val PaperSansFamily: FontFamily = FontFamily.Default

/** Exact typography, spacing, and opacity values exported for the chat transcript. */
internal object ChatVisualTokens {
    val MessageBodyFontSize: TextUnit = 15.sp
    val MessageBodyLineHeight: TextUnit = 21.sp
    val SenderFontSize: TextUnit = 13.sp
    val SenderLineHeight: TextUnit = 16.sp
    val SystemActionFontSize: TextUnit = 12.sp
    val SystemActionLineHeight: TextUnit = 16.sp
    val SystemTimeFontSize: TextUnit = 10.sp

    /** Cards of one run sit close; a new speaker or run gets air above it. */
    val PaperGroupedSpacing: Dp = 3.dp
    val PaperNewRunSpacing: Dp = 14.dp

    // MARK: - Bubble geometry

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

    const val SenderSuffixAlpha: Float = 0.60f
    const val HighlightAlpha: Float = 0.20f

    val MessageBodyStyle = TextStyle(
        fontFamily = PaperSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = MessageBodyFontSize,
        lineHeight = MessageBodyLineHeight,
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
