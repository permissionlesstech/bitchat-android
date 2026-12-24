package com.bitchat.android.ui.message

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.util.RtlBidiHelper
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Time and delivery state under a run: `09:16` and the mark of the state. Failures turn warm red and say so; with
 * [onRetry] the whole label is the button that sends the message again.
 */
@Composable
fun PaperMessageMeta(
    message: BitchatMessage,
    isSelf: Boolean,
    timeFormatter: SimpleDateFormat,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    // Receipts exist only in private chats, but a photo or file can fail to go out anywhere.
    val status = message.deliveryStatus.takeIf {
        isSelf && (message.isPrivate || it is DeliveryStatus.Failed)
    }
    val state = MetaState(status, canRetry = status is DeliveryStatus.Failed && onRetry != null)
    if (!isSelf) {
        MetaLabel(message, state, timeFormatter, onRetry, modifier)
        return
    }
    // The words of a failure take the place of the time; a new receipt only changes the mark.
    PaperSwap(
        state = state,
        modifier = modifier,
        // On the side the label stands on.
        alignment = Alignment.CenterEnd,
        contentKey = { it.isFailed to it.canRetry },
    ) { shown -> MetaLabel(message, shown, timeFormatter, onRetry) }
}

private data class MetaState(val status: DeliveryStatus?, val canRetry: Boolean) {
    val isFailed get() = status is DeliveryStatus.Failed
}

@Composable
private fun MetaLabel(
    message: BitchatMessage,
    state: MetaState,
    timeFormatter: SimpleDateFormat,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    val status = state.status
    val failed = state.isFailed
    val canRetry = state.canRetry
    val color = if (failed) palette.accentRed else palette.inkFaint
    Row(
        modifier = if (canRetry) {
            modifier
                .clip(PaperShapes.Chip)
                .clickable(role = Role.Button, onClick = { onRetry?.invoke() })
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp)
        } else {
            // A failure keeps some air below it, so it reads as belonging to the card above.
            modifier.padding(start = 6.dp, end = 6.dp, top = 5.dp, bottom = if (failed) 10.dp else 0.dp)
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (failed) {
            Icon(PaperIcons.CircleAlert, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        }
        val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
        // The retry line says what to do; when it was written matters only once it is sent.
        if (!canRetry) {
            val time = buildString {
                append(RtlBidiHelper.isolate(timeFormatter.format(message.timestamp)))
                message.powDifficulty?.takeIf { it > 0 }?.let { append(" · ⛨${it}b") }
            }.uppercase(locale)
            // Transfer progress: the file is still on its way out.
            val progress = (status as? DeliveryStatus.PartiallyDelivered)?.takeIf { it.total > 0 }?.let {
                " · " + NumberFormat.getPercentInstance(locale).format(it.reached.toDouble() / it.total)
            }
            // One text to a screen reader.
            Row(
                modifier = Modifier.clearAndSetSemantics { this.text = AnnotatedString(time + progress.orEmpty()) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = time, style = PaperType.monoLabel, color = color, maxLines = 1)
                // Apart from the time, which glides aside for it and for each digit it gains.
                PaperReveal(progress, style = PaperRevealStyle.Inline) {
                    Text(
                        text = it,
                        style = PaperType.monoLabel,
                        color = color,
                        maxLines = 1,
                        modifier = Modifier.animateContentSize(
                            tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
                        ),
                    )
                }
            }
        }
        if (failed) {
            Text(
                text = stringResource(
                    if (canRetry) R.string.message_not_delivered_retry else R.string.group_message_not_delivered
                ).uppercase(locale),
                style = PaperType.monoLabel,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (status != null) {
            DeliveryStatusIcon(status = status)
        }
    }
}
