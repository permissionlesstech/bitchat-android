package com.bitchat.android.ui.chat

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.PaperSansFamily
import com.bitchat.android.ui.theme.PaperType

/** Height of the chat top bar: the one all pages use, so 44.dp tap targets fit properly. */
val ChatHeaderHeight = PageHeaderHeight

/**
 * The single visible glyph size used by every icon in the top bar.
 *
 * The Figma header pairs 16 px icons with compact labels. At our 17sp header scale, 19dp preserves
 * that icon-to-cap-height relationship without affecting the surrounding 44dp touch targets.
 */
internal val HeaderIconSize = 19.dp

/**
 * Text size for the top bar's titles.
 *
 * A step up from the 15.sp body scale. The bar is the app's primary status readout and was
 * noticeably harder to read than the messages below it; the extra point costs nothing because
 * the bar's height is driven by [HeaderTapTarget], not by the text.
 */
private val HeaderTextSize = 17.sp

/** Header titles: sans, semibold. Names come in any script, so no letter spacing. */
internal val HeaderTitleStyle = TextStyle(
    fontFamily = PaperSansFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = HeaderTextSize,
    lineHeight = 22.sp,
)

/** Counts in the header cluster: machine values, so mono. */
internal val HeaderCountStyle = TextStyle(
    fontFamily = BitchatFontFamily,
    fontWeight = FontWeight.Medium,
    fontSize = 13.sp,
    lineHeight = 16.sp,
)

/** Minimum tap target for every interactive element in the header. */
internal val HeaderTapTarget = 44.dp

/** What a [BackButton] takes too. */
internal val HeaderButtonTarget = 48.dp

/** Between a title's mark and its name. */
internal val HeaderGlyphGap = 8.dp

/** Around a title, inside its tap target. */
internal val HeaderTitleInset = 6.dp

/** Corner radius for the header's tappable label+icon clusters. */
internal val HeaderClusterShape = RoundedCornerShape(8.dp)

/**
 * Edge insets for the bar.
 *
 * Asymmetric because the leading glyph sits in a 44.dp tap target whose padding already supplies
 * some optical inset, while the trailing action's does the same on the other side.
 */
internal val HeaderInsetStart = 12.dp
internal val HeaderInsetEnd = 8.dp

/** Geohashes in the header are machine values, so mono. */
internal val HeaderGeohashStyle = PaperType.monoValue.copy(
    fontWeight = FontWeight.SemiBold,
    fontSize = 16.sp,
    lineHeight = 22.sp,
    // `#u4pr` reads left to right in every language.
    textDirection = TextDirection.Ltr,
)
