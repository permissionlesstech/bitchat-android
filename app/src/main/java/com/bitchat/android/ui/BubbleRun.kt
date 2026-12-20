package com.bitchat.android.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Where a bubble sits inside a run of consecutive messages from the same author.
 *
 * Provided per row by [MessageItem] so every bubble flavour (text, photo, voice, file) can pick
 * its corner shape and decide whether to show the author's name without threading three more
 * parameters through each media composable.
 */
@Immutable
data class BubbleRun(
    /** First bubble of the run: carries the author's name. */
    val isFirst: Boolean = true,
    /** Last bubble of the run: carries the tail corner and the avatar beside it. */
    val isLast: Boolean = true,
    /**
     * Whether the conversation has more than one other author, so names and avatars help.
     * False in 1:1 private chats, where the header already says who is talking.
     */
    val showAuthor: Boolean = true,
)

val LocalBubbleRun = compositionLocalOf { BubbleRun() }

/**
 * Bubble outline for a position in a run: 18 dp on free corners, 6 dp where the bubble joins
 * its neighbour on the author's side, and a 4 dp tail on the last bubble.
 */
fun bubbleShape(isSelf: Boolean, run: BubbleRun): RoundedCornerShape {
    val free = ChatVisualTokens.BubbleCornerRadius
    val joined = ChatVisualTokens.BubbleJoinedRadius
    val top = if (run.isFirst) free else joined
    val bottom = if (run.isLast) ChatVisualTokens.BubbleTailRadius else joined
    return if (isSelf) {
        RoundedCornerShape(topStart = free, topEnd = top, bottomEnd = bottom, bottomStart = free)
    } else {
        RoundedCornerShape(topStart = top, topEnd = free, bottomEnd = free, bottomStart = bottom)
    }
}

/** Same as [bubbleShape] with the media corner radius on the free corners. */
fun mediaShape(isSelf: Boolean, run: BubbleRun): RoundedCornerShape {
    val free = ChatVisualTokens.MediaCornerRadius
    val joined = ChatVisualTokens.BubbleJoinedRadius
    val top = if (run.isFirst) free else joined
    val bottom = if (run.isLast) ChatVisualTokens.BubbleTailRadius else joined
    return if (isSelf) {
        RoundedCornerShape(topStart = free, topEnd = top, bottomEnd = bottom, bottomStart = free)
    } else {
        RoundedCornerShape(topStart = top, topEnd = free, bottomEnd = free, bottomStart = bottom)
    }
}

/**
 * Colours of the bubble a piece of media sits in, or null outside a bubble (Matrix mode).
 * Lets the voice player, file card and payment card pick readable colours on a green own bubble
 * without new parameters on each of them.
 */
val LocalBubbleContent = compositionLocalOf<BubbleColors?> { null }

/** Colours of text and meta inside a bubble. */
@Immutable
data class BubbleColors(val container: Color, val content: Color, val muted: Color, val accent: Color)

@Composable
fun bubbleColors(isSelf: Boolean): BubbleColors {
    val palette = LocalBitchatPalette.current
    val colors = MaterialTheme.colorScheme
    return if (isSelf) {
        BubbleColors(palette.bubbleOwn, palette.onBubbleOwn, palette.onBubbleOwnMuted, palette.onBubbleOwn)
    } else {
        BubbleColors(palette.bubbleOther, colors.onSurface, palette.onBubbleOtherMuted, colors.primary)
    }
}

/**
 * Time (and delivery ticks for own private messages) riding inside a bubble.
 *
 * [overMedia] draws it as a frosted pill for use on top of a photo.
 */
@Composable
fun BubbleMeta(
    message: BitchatMessage,
    isSelf: Boolean,
    timeFormatter: SimpleDateFormat,
    modifier: Modifier = Modifier,
    overMedia: Boolean = false,
    tint: Color = Color.Unspecified,
) {
    val palette = LocalBitchatPalette.current
    val color = when {
        overMedia -> Color.White
        tint != Color.Unspecified -> tint
        else -> bubbleColors(isSelf).muted
    }
    Row(
        modifier = modifier
            .then(
                if (overMedia) {
                    Modifier.clip(CircleShape).background(palette.mediaScrim).padding(horizontal = 7.dp, vertical = 2.dp)
                } else {
                    Modifier
                }
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = buildString {
                append(timeFormatter.format(message.timestamp))
                message.powDifficulty?.takeIf { it > 0 }?.let { append(" ⛨${it}b") }
            },
            style = ChatVisualTokens.MetaStyle,
            color = color,
            maxLines = 1,
        )
        if (isSelf && message.isPrivate) {
            message.deliveryStatus?.let { status ->
                DeliveryStatusIcon(status = status, onBubble = !overMedia, overMedia = overMedia)
            }
        }
    }
}

/** Centered date chip ("Today", "Yesterday", "Mon, 3 Jun") between days of a conversation. */
@Composable
fun DateSeparator(date: Date, modifier: Modifier = Modifier) {
    val label = formatDayLabel(date)
    Box(modifier = modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f))
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .semantics { heading() },
        )
    }
}

private fun formatDayLabel(date: Date): String {
    val now = System.currentTimeMillis()
    val days = (startOfDay(now) - startOfDay(date.time)) / DateUtils.DAY_IN_MILLIS
    return if (days in 0..1) {
        // Localised "Today" / "Yesterday" from the platform.
        DateUtils.getRelativeTimeSpanString(date.time, now, DateUtils.DAY_IN_MILLIS).toString()
    } else {
        val sameYear = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR) ==
            Calendar.getInstance().apply { time = date }.get(Calendar.YEAR)
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(
            Locale.getDefault(),
            if (sameYear) "EEEdMMM" else "EEEdMMMyyyy",
        )
        SimpleDateFormat(pattern, Locale.getDefault()).format(date)
    }
}

private fun startOfDay(millis: Long): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** True when [a] and [b] fall on different calendar days. */
fun isDifferentDay(a: Date, b: Date): Boolean = startOfDay(a.time) != startOfDay(b.time)
