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
 * The UI type family: the platform sans (Roboto Flex on current Android). Every title, label,
 * button and message body reads in it.
 */
internal val BitchatFontFamily: FontFamily = FontFamily.Default

/**
 * The bundled Geist Mono family, for text that is data rather than prose: in-bubble
 * timestamps, `#abcd` peer suffixes, fingerprints, geohash codes, peer IDs, byte sizes and the
 * debug sheet. Bundled in the APK so these metrics never depend on the device.
 */
internal val BitchatMonoFontFamily = FontFamily(
    Font(R.font.geist_mono_regular, FontWeight.Normal),
    Font(R.font.geist_mono_medium, FontWeight.Medium),
    Font(R.font.geist_mono_semibold, FontWeight.SemiBold),
    Font(R.font.geist_mono_bold, FontWeight.Bold),
)

/** Exact typography, spacing, and geometry values for the chat transcript. */
internal object ChatVisualTokens {
    val MessageBodyFontSize: TextUnit = 15.sp
    val MessageBodyLineHeight: TextUnit = 20.sp
    val SenderFontSize: TextUnit = 13.sp
    val SenderLineHeight: TextUnit = 17.sp
    val SystemActionFontSize: TextUnit = 12.sp
    val SystemActionLineHeight: TextUnit = 16.sp
    val SystemTimeFontSize: TextUnit = 11.sp
    val MetaFontSize: TextUnit = 11.sp

    /** Space above a bubble that continues the same author's run. */
    val MessageItemSpacing: Dp = 2.dp
    /** Space above the first bubble of a new run. */
    val NewRunSpacing: Dp = 10.dp
    val SenderTopPadding: Dp = 0.dp
    val SenderToBodySpacing: Dp = 1.dp

    // MARK: - Bubble geometry

    /** Corner on the free corners of a message bubble. */
    val BubbleCornerRadius: Dp = 18.dp

    /** Corner on the author's side where a bubble joins the next or previous one in a run. */
    val BubbleJoinedRadius: Dp = 6.dp

    /** Corner on the author's side of the last bubble of a run: a subtle tail. */
    val BubbleTailRadius: Dp = 4.dp

    /** Padding inside a bubble, around the text. */
    val BubblePaddingHorizontal: Dp = 12.dp
    val BubblePaddingVertical: Dp = 7.dp

    /** A bubble never grows past this fraction of the list width, so long lines still wrap. */
    const val BubbleMaxWidthFraction: Float = 0.78f

    /** Avatar beside the last bubble of someone else's run. */
    val AvatarSize: Dp = 30.dp
    val AvatarGap: Dp = 6.dp

    /** Corners of photos and other frameless media. */
    val MediaCornerRadius: Dp = 16.dp
    /** Width of photos, voice notes and file cards. */
    val MediaWidth: Dp = 240.dp

    const val SenderSuffixAlpha: Float = 0.55f
    const val HighlightAlpha: Float = 0.16f
    const val MutedTextAlpha: Float = 0.50f

    val MessageBodyStyle = TextStyle(
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = MessageBodyFontSize,
        lineHeight = MessageBodyLineHeight,
    )

    /** The terminal-style "Matrix" transcript keeps Geist Mono for its body text. */
    val MatrixBodyStyle = TextStyle(
        fontFamily = BitchatMonoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )

    val SenderStyle = TextStyle(
        fontFamily = BitchatFontFamily,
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

    /** Time, receipts and sizes riding inside bubbles. */
    val MetaStyle = TextStyle(
        fontFamily = BitchatMonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = MetaFontSize,
        lineHeight = 14.sp,
    )
}
