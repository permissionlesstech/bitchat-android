package com.bitchat.android.ui.replies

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ParsedReply
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.ui.peerIdentityForMessage

private val QuoteShape = RoundedCornerShape(6.dp)
private val QuoteBarWidth = 3.dp
private val QuoteFontSize = 13.sp
private val QuoteLineHeight = 17.sp
private const val QuoteInsetAlpha = 0.55f

/**
 * Colour for a quoted author: this user's own colour, the colour of the [quoted] message's
 * author when it is on screen, or a neutral tone for someone who is not.
 */
@Composable
fun quoteAccentColor(quotedSender: String, quoted: BitchatMessage?, isOwnName: Boolean): Color {
    val palette = LocalBitchatPalette.current
    return when {
        isOwnName -> palette.accentOrange
        quoted != null -> colorForPeer(peerIdentityForMessage(quoted), palette)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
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
    // Inside a bubble the quote is a darker inset of the bubble itself; on a green own bubble
    // its bar and name take the bubble's text colour, as peer colours would not read there.
    val bubble = com.bitchat.android.ui.LocalBubbleContent.current
    val palette = LocalBitchatPalette.current
    val ownBubble = bubble != null && bubble.container == palette.bubbleOwn
    val barColor = if (ownBubble) bubble!!.content else accent
    val inset = when {
        ownBubble -> Color.Black.copy(alpha = 0.12f)
        bubble != null -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
        else -> MaterialTheme.colorScheme.surface.copy(alpha = QuoteInsetAlpha)
    }
    val snippetColor = bubble?.content?.copy(alpha = 0.78f) ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
    Row(
        modifier = modifier
            .height(IntrinsicSize.Min)
            .clip(QuoteShape)
            .background(inset)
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
                .background(barColor)
        )
        Column(Modifier.padding(start = 8.dp, end = 10.dp, top = 5.dp, bottom = 6.dp)) {
            Text(
                text = if (bubble != null) quote.quotedSender else "@${quote.quotedSender}",
                fontFamily = BitchatFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = QuoteFontSize,
                lineHeight = QuoteLineHeight,
                color = barColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = quote.quotedSnippet,
                fontFamily = BitchatFontFamily,
                fontSize = QuoteFontSize,
                lineHeight = QuoteLineHeight,
                color = snippetColor,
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
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(start = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(QuoteBarWidth)
                .height(34.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accent)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.reply_banner_title, sender),
                fontFamily = BitchatFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = QuoteFontSize,
                lineHeight = QuoteLineHeight,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = snippet,
                fontFamily = BitchatFontFamily,
                fontSize = QuoteFontSize,
                lineHeight = QuoteLineHeight,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onCancel) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.cd_cancel_reply),
                tint = palette.textTertiary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** A reply's quote, with the message it quotes when that is in the conversation. */
@Immutable
data class ShownQuote(val quote: ParsedReply, val quoted: BitchatMessage?)
