package com.bitchat.watch.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.CurvedTextStyle
import androidx.wear.compose.material3.Typography
import com.bitchat.android.ui.theme.BitchatFontFamily

/** Reading face: the watch's own sans, as on the phone. */
private val WearSansFamily: FontFamily = FontFamily.Default

/**
 * Wear Material's tokens name the device's flex font explicitly, so `defaultFontFamily` alone
 * leaves titles, buttons and dialogs in another face than the messages. Set the family on every
 * role; what is meant to look like data opts into the mono styles of [ChatVisualTokens].
 */
val BitchatWearTypography: Typography = Typography().let { base ->
    fun TextStyle.sans() = copy(fontFamily = WearSansFamily)
    fun CurvedTextStyle.sans() = merge(CurvedTextStyle(fontFamily = WearSansFamily))
    Typography(
        arcLarge = base.arcLarge.sans(),
        arcMedium = base.arcMedium.sans(),
        arcSmall = base.arcSmall.sans(),
        displayLarge = base.displayLarge.sans(),
        displayMedium = base.displayMedium.sans(),
        displaySmall = base.displaySmall.sans(),
        titleLarge = base.titleLarge.sans(),
        titleMedium = base.titleMedium.sans(),
        titleSmall = base.titleSmall.sans(),
        labelLarge = base.labelLarge.sans(),
        labelMedium = base.labelMedium.sans(),
        labelSmall = base.labelSmall.sans(),
        bodyLarge = base.bodyLarge.sans(),
        bodyMedium = base.bodyMedium.sans(),
        bodySmall = base.bodySmall.sans(),
        bodyExtraSmall = base.bodyExtraSmall.sans(),
        numeralExtraLarge = base.numeralExtraLarge.sans(),
        numeralLarge = base.numeralLarge.sans(),
        numeralMedium = base.numeralMedium.sans(),
        numeralSmall = base.numeralSmall.sans(),
        numeralExtraSmall = base.numeralExtraSmall.sans(),
    )
}

/**
 * Sans to read, mono to label: names, messages and statements use the sans, while times, counts
 * and states are in Geist Mono.
 */
object ChatVisualTokens {
    val MessageBodyStyle = TextStyle(
        fontFamily = WearSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    )

    val SenderStyle = TextStyle(
        fontFamily = WearSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 15.sp,
    )

    /** The name of a person or a thing in a row. */
    val RowTitleStyle = SenderStyle.copy(fontSize = 14.sp, lineHeight = 18.sp)

    /** Hints and lines under a title. */
    val SystemActionStyle = TextStyle(
        fontFamily = WearSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 15.sp,
    )

    /** The quietest line on an instrument. */
    val HintStyle = SystemActionStyle.copy(fontSize = 11.sp, lineHeight = 14.sp)

    val TimestampStyle = TextStyle(
        fontFamily = BitchatFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 12.sp,
    )

    /** Counts, durations and codes. */
    val MonoValueStyle = TimestampStyle.copy(fontSize = 12.sp, lineHeight = 16.sp)
}
