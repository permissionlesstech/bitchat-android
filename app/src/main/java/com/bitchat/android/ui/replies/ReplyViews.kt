package com.bitchat.android.ui.replies

import androidx.compose.ui.text.style.TextDirection
import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ParsedReply
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.ui.peerIdentityForMessage
import com.bitchat.android.ui.LocalPaperBubbleStyle
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import androidx.compose.ui.text.TextStyle

private val QuoteShape = RoundedCornerShape(6.dp)
private val QuoteBarWidth = 3.dp
private val QuoteFontSize = 12.sp
private val QuoteLineHeight = 16.sp
private const val QuoteInsetAlpha = 0.55f

/**
 * Colour for a quoted author: this user's own colour, the colour of the [quoted] message's
 * author when it is on screen, or a neutral tone for someone who is not.
 */
@Composable
fun quoteAccentColor(quotedSender: String, quoted: BitchatMessage?, isOwnName: Boolean): Color {
    val palette = LocalPaperPalette.current
    return when {
        isOwnName -> palette.accentOrange
        quoted != null -> colorForPeer(peerIdentityForMessage(quoted), palette)
        else -> palette.inkMuted
    }
}

/**
 * The quote at the top of a reply: who was quoted and what they said. Tapping it shows the
 * original message; a long press opens the reply's own menu, like the rest of the message.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QuotedMessagePreview(
    quote: ParsedReply,
    accent: Color,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(
        R.string.cd_quoted_message,
        quote.quotedSender,
        quote.quotedSnippet
    )
    val showOriginal = stringResource(R.string.reply_show_original)
    val haptic = LocalHapticFeedback.current
    val palette = LocalPaperPalette.current
    // Inside a Soft Paper card the quote is a sunken well in sans; in the text transcript it
    // stays a mono inset. Peer hues lack contrast on ink, so the user's own card uses onInk.
    val bubble = LocalPaperBubbleStyle.current
    val railColor = if (bubble?.isInk == true) bubble.content else accent
    val nameStyle = if (bubble != null) {
        MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    } else {
        TextStyle(fontFamily = BitchatFontFamily, fontWeight = FontWeight.SemiBold, fontSize = QuoteFontSize, lineHeight = QuoteLineHeight)
    }
    val snippetStyle = if (bubble != null) {
        MaterialTheme.typography.bodySmall
    } else {
        TextStyle(fontFamily = BitchatFontFamily, fontSize = QuoteFontSize, lineHeight = QuoteLineHeight)
    }
    Row(
        modifier = modifier
            .height(IntrinsicSize.Min)
            .clip(if (bubble != null) RoundedCornerShape(12.dp) else QuoteShape)
            .background(bubble?.well ?: palette.sunken.copy(alpha = QuoteInsetAlpha))
            .combinedClickable(
                role = Role.Button,
                onClickLabel = showOriginal,
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                },
            )
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Box(
            Modifier
                .width(QuoteBarWidth)
                .fillMaxHeight()
                .background(railColor)
        )
        Column(Modifier.padding(start = 9.dp, end = 12.dp, top = 6.dp, bottom = 7.dp)) {
            Text(
                text = if (bubble != null) quote.quotedSender else RtlBidiHelper.isolateLtr("@${quote.quotedSender}"),
                style = nameStyle,
                color = railColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = quote.quotedSnippet,
                style = snippetStyle.copy(textDirection = TextDirection.Content),
                color = bubble?.muted ?: palette.inkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Shown above the composer while a reply is being written. */
@Composable
fun ReplyComposerBanner(
    sender: String,
    snippet: String,
    accent: Color,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 8.dp, top = 10.dp, bottom = 2.dp)
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(QuoteBarWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(accent)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.reply_banner_title, sender),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = snippet,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PaperIconButton(
            icon = PaperIcons.Close,
            contentDescription = stringResource(R.string.cd_cancel_reply),
            onClick = onCancel,
            size = 30.dp,
            iconSize = 15.dp,
            elevated = false,
        )
    }
}

/** A reply's quote, with the message it quotes when that is in the conversation. */
@Immutable
data class ShownQuote(val quote: ParsedReply, val quoted: BitchatMessage?)
