package com.bitchat.android.ui

import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperRuleLabel
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.ui.theme.BitchatPalette
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.MessageSenderTextStyle
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.colorForPeer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date

/*
 * The Soft Paper transcript.
 *
 * Other people's messages are white cards (lifted charcoal at night), the user's own are solid
 * ink. Cards of one run stack into a single paper object: the corners where they meet tighten to
 * [ChatVisualTokens.BubbleTailRadius]. The speaker's name, with an identity dot, sits above the
 * first card of a run; time and delivery state sit under the last one as a small mono label.
 */

/** Colours for content drawn inside a message card, which differ between card and ink. */
@Immutable
data class PaperBubbleStyle(
    val container: Color,
    val content: Color,
    val muted: Color,
    val faint: Color,
    val link: Color,
    /** Fill for wells inside the card: quotes, file glyphs, ecash tickets' stubs. */
    val well: Color,
    val isInk: Boolean,
)

/** The style of the card currently being drawn; media items read it to match their bubble. */
val LocalPaperBubbleStyle = staticCompositionLocalOf<PaperBubbleStyle?> { null }

/**
 * Where a row sits in its run, and the reactions to draw under its card. Provided by the message
 * list for each row so every message type's frame can read it without threading parameters
 * through each media item.
 */
@Immutable
data class PaperRowContext(
    val endsRun: Boolean = true,
    val reactions: (@Composable () -> Unit)? = null,
)

val LocalPaperRowContext = compositionLocalOf { PaperRowContext() }

fun paperBubbleStyle(palette: BitchatPalette, isSelf: Boolean): PaperBubbleStyle = if (isSelf) {
    PaperBubbleStyle(
        container = palette.ink,
        content = palette.onInk,
        muted = palette.onInk.copy(alpha = 0.72f),
        faint = palette.onInk.copy(alpha = 0.5f),
        link = palette.onInk,
        well = palette.onInk.copy(alpha = if (palette.isDark) 0.08f else 0.12f),
        isInk = true,
    )
} else {
    PaperBubbleStyle(
        container = palette.card,
        content = palette.ink,
        muted = palette.inkMuted,
        faint = palette.inkFaint,
        link = palette.accentGreen,
        well = palette.sunken,
        isInk = false,
    )
}

/**
 * Card shape for one message: full corners, except where it meets the previous or next card of
 * the same run, on the speaker's side.
 */
fun paperBubbleShape(isSelf: Boolean, startsRun: Boolean, endsRun: Boolean): Shape {
    val full = ChatVisualTokens.BubbleCornerRadius
    val joined = ChatVisualTokens.BubbleTailRadius
    val top = if (startsRun) full else joined
    val bottom = if (endsRun) full else joined
    return if (isSelf) {
        RoundedCornerShape(topStart = full, topEnd = top, bottomEnd = bottom, bottomStart = full)
    } else {
        RoundedCornerShape(topStart = top, topEnd = full, bottomEnd = full, bottomStart = bottom)
    }
}

/** Name line above the first card of a run: identity dot, name, faint `#abcd` suffix. */
@Composable
fun PaperSenderLine(
    message: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    onNicknameClick: ((String) -> Unit)?,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBitchatPalette.current
    val haptic = LocalHapticFeedback.current
    val identity = remember(message) { peerIdentityForMessage(message) }
    val dot = remember(identity, palette) { colorForPeer(identity, palette) }
    val nameText = remember(message, currentUserNickname, myPeerID, palette) {
        val (base, suffix) = splitSuffix(message.sender)
        buildAnnotatedString {
            val start = length
            withStyle(SpanStyle(color = palette.ink)) { append(truncateNickname(base)) }
            addStringAnnotation("nickname_click", message.sender, start, length)
            if (suffix.isNotEmpty()) {
                withStyle(
                    SpanStyle(
                        color = palette.inkFaint,
                        fontFamily = PaperType.monoLabel.fontFamily,
                        fontSize = PaperType.monoValue.fontSize,
                    )
                ) { append(" $suffix") }
            }
        }
    }
    Row(
        modifier = modifier.padding(start = 4.dp, end = 4.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PaperDot(color = dot, size = 8.dp)
        if (message.isBridged) {
            Icon(
                imageVector = Icons.Filled.Hub,
                contentDescription = stringResource(R.string.cd_bridged_message),
                tint = palette.inkFaint,
                modifier = Modifier.size(12.dp),
            )
        }
        AnnotatedClickableText(
            text = nameText,
            annotationTags = listOf("nickname_click"),
            onAnnotationClick = { tag, item ->
                if (tag == "nickname_click" && onNicknameClick != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onNicknameClick.invoke(item)
                    true
                } else {
                    false
                }
            },
            onLongPress = onLongPress,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            style = MessageSenderTextStyle,
        )
    }
}

/**
 * Time and delivery state under a run: `09:16 ✓✓`. Failures turn warm red and say so.
 */
@Composable
fun PaperMessageMeta(
    message: BitchatMessage,
    isSelf: Boolean,
    timeFormatter: SimpleDateFormat,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBitchatPalette.current
    val status = if (isSelf && message.isPrivate) message.deliveryStatus else null
    val failed = status is DeliveryStatus.Failed
    val color = if (failed) palette.accentRed else palette.inkFaint
    Row(
        modifier = modifier.padding(start = 6.dp, end = 6.dp, top = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (failed) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        }
        val text = buildString {
            append(timeFormatter.format(message.timestamp))
            message.powDifficulty?.takeIf { it > 0 }?.let { append(" · ⛨${it}b") }
            if (status is DeliveryStatus.PartiallyDelivered && status.total > 0) {
                append(" · ${status.reached}/${status.total}")
            }
        }
        Text(text = text.uppercase(), style = PaperType.monoLabel, color = color, maxLines = 1)
        if (failed) {
            Text(
                text = stringResource(R.string.group_message_not_delivered).uppercase(),
                style = PaperType.monoLabel,
                color = color,
                maxLines = 1,
            )
        } else if (status != null) {
            DeliveryStatusIcon(status = status)
        }
    }
}

/**
 * Frame shared by every message in the Soft Paper transcript: the name line, the card (or a bare
 * slot for figures that bring their own frame), reactions and the meta label.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PaperMessageFrame(
    message: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    showSender: Boolean,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** False for content that draws its own frame (photos). */
    card: Boolean = true,
    contentPadding: Dp = 0.dp,
    /** Drawn after the card and before the meta label, e.g. a payment ticket. */
    below: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val row = LocalPaperRowContext.current
    val endsRun = row.endsRun
    val palette = LocalBitchatPalette.current
    val haptic = LocalHapticFeedback.current
    val isSelf = message.isFromSelf(currentUserNickname, myPeerID)
    val failed = isSelf && message.deliveryStatus is DeliveryStatus.Failed
    // A failed send drops out of ink onto a plain card, so it reads as "not sent" at a glance;
    // its content colours must follow the card, not the ink.
    val style = remember(palette, isSelf, failed) { paperBubbleStyle(palette, isSelf && !failed) }
    val shape = remember(isSelf, showSender, endsRun) { paperBubbleShape(isSelf, showSender, endsRun) }
    val longPress: () -> Unit = {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onLongPress?.invoke()
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (isSelf) Alignment.End else Alignment.Start,
    ) {
        if (showSender && !isSelf) {
            PaperSenderLine(
                message = message,
                currentUserNickname = currentUserNickname,
                myPeerID = myPeerID,
                onNicknameClick = onNicknameClick,
                onLongPress = longPress,
            )
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val maxCard = maxWidth * ChatVisualTokens.BubbleMaxWidthFraction
            Column(
                modifier = Modifier.align(if (isSelf) Alignment.CenterEnd else Alignment.CenterStart),
                horizontalAlignment = if (isSelf) Alignment.End else Alignment.Start,
            ) {
                CompositionLocalProvider(
                    LocalPaperBubbleStyle provides style,
                    LocalContentColor provides style.content,
                ) {
                    if (card) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = maxCard)
                                .paperSurface(
                                    palette = palette,
                                    shape = shape,
                                    color = style.container,
                                    elevation = if (style.isInk) PaperElevation.Flat else PaperElevation.Raised,
                                ).then(
                                    if (failed) Modifier.border(1.dp, palette.accentRed.copy(alpha = 0.45f), shape) else Modifier
                                )
                                .combinedClickable(
                                    interactionSource = null,
                                    indication = null,
                                    enabled = onLongPress != null,
                                    onClick = {},
                                    onLongClick = longPress,
                                )
                                .padding(contentPadding),
                            content = content,
                        )
                    } else {
                        Column(modifier = Modifier.widthIn(max = maxCard), content = content)
                    }
                    below?.invoke(this)
                }
            }
        }
        row.reactions?.invoke()
        if (endsRun || failed) {
            PaperMessageMeta(message = message, isSelf = isSelf, timeFormatter = timeFormatter)
        }
    }
}

/** Background narration ("Tor started"), centred and quiet. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PaperSystemLine(
    message: BitchatMessage,
    timeFormatter: SimpleDateFormat,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBitchatPalette.current
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 6.dp)
            .combinedClickable(
                interactionSource = null,
                indication = null,
                onClick = {},
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress?.invoke()
                },
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PaperDot(color = palette.accentGreen, size = 6.dp)
            Spacer(Modifier.width(7.dp))
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = palette.inkMuted)) { append(message.content) }
                    withStyle(
                        SpanStyle(
                            color = palette.inkFaint,
                            fontFamily = PaperType.monoLabel.fontFamily,
                            fontSize = PaperType.monoLabel.fontSize,
                            letterSpacing = PaperType.monoLabel.letterSpacing,
                        )
                    ) { append("  " + timeFormatter.format(message.timestamp)) }
                },
                style = ChatVisualTokens.SystemActionStyle.copy(fontFamily = PaperType.title.fontFamily),
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** True when [current] falls on a different calendar day from [previous]. */
fun startsNewDay(previous: BitchatMessage?, current: BitchatMessage): Boolean {
    if (previous == null) return true
    val a = Calendar.getInstance().apply { time = previous.timestamp }
    val b = Calendar.getInstance().apply { time = current.timestamp }
    return a.get(Calendar.YEAR) != b.get(Calendar.YEAR) ||
        a.get(Calendar.DAY_OF_YEAR) != b.get(Calendar.DAY_OF_YEAR)
}

/** `TODAY`, `YESTERDAY` or a short date, localised by the platform, between two hairlines. */
@Composable
fun PaperDayDivider(date: Date, modifier: Modifier = Modifier) {
    val label = remember(date) {
        DateUtils.getRelativeTimeSpanString(
            date.time,
            System.currentTimeMillis(),
            DateUtils.DAY_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_DATE,
        ).toString()
    }
    Box(modifier = modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp)) {
        PaperRuleLabel(text = label)
    }
}
