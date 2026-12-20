package com.bitchat.watch.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Typography
import com.bitchat.watch.R

/**
 * The watch reads in Wear Material's own sans (the device flex face), like the phone reads in
 * the platform sans: titles, buttons, labels and message bodies all use the stock type scale.
 */
val BitchatWearTypography: Typography = Typography()

/** The sans UI family: the same face Wear Material's type scale names. */
val BitchatFontFamily: FontFamily = BitchatWearTypography.bodyMedium.fontFamily ?: FontFamily.Default

/**
 * Geist Mono, bundled so its metrics never depend on the device. Only for text that is data:
 * in-bubble times, peer IDs, verification codes, durations, sizes and debug values.
 */
val BitchatMonoFontFamily = FontFamily(
    Font(R.font.geist_mono_regular, FontWeight.Normal),
    Font(R.font.geist_mono_medium, FontWeight.Medium),
    Font(R.font.geist_mono_semibold, FontWeight.SemiBold),
    Font(R.font.geist_mono_bold, FontWeight.Bold),
)

/** Exact type for the chat transcript, sized for a ~1.4" round display. */
object ChatVisualTokens {
    private val base = BitchatWearTypography

    val MessageBodyStyle: TextStyle = base.bodyMedium.copy(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    )

    val SenderStyle: TextStyle = base.labelSmall.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 15.sp,
    )

    val SystemActionStyle: TextStyle = base.bodySmall.copy(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 15.sp,
    )

    /** In-bubble time and other compact data: mono, never prose. */
    val TimestampStyle = TextStyle(
        fontFamily = BitchatMonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 12.sp,
    )

    /** Corner on the free corners of a bubble, on the joined side of a run, and at its tail. */
    val BubbleCornerRadius: Dp = 16.dp
    val BubbleJoinedRadius: Dp = 6.dp
    val BubbleTailRadius: Dp = 4.dp

    /** A bubble never grows past this fraction of the row, so the author side stays legible. */
    const val BubbleMaxWidthFraction = 0.86f
    const val SenderSuffixAlpha = 0.55f
}
