package com.bitchat.android.ui.media

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.ui.theme.BitchatMotion

/*
 * What a media card shows of its message being sent. None of it may take part in the size of the
 * card: a send starts and ends while the card is on screen, often while it is still sliding in, and
 * every message above it would move with it. So cancelling takes the place of what cannot be used
 * during a send, and progress is drawn over the card.
 */

/** How much of this message's file has gone out, 0..1; null when it is not being sent. */
internal val BitchatMessage.sendProgress: Float?
    get() = (deliveryStatus as? DeliveryStatus.PartiallyDelivered)
        ?.takeIf { it.total > 0 && it.reached < it.total }
        ?.let { it.reached.toFloat() / it.total }

internal fun BitchatMessage.canCancelSend(currentUserNickname: String): Boolean =
    sender == currentUserNickname && deliveryStatus is DeliveryStatus.PartiallyDelivered

/** The progress of a send as it is drawn. Read it while drawing; it changes on every frame. */
@Stable
internal class SendProgress(fraction: State<Float>, presence: State<Float>) {
    /** Eased between the steps it is reported in. Stays where it was once the send is over. */
    val fraction: Float by fraction

    /** 1 while sending, falling to 0 once the send is over. */
    val presence: Float by presence

    val isShown: Boolean by derivedStateOf { this.presence > 0f }
}

@Composable
internal fun rememberSendProgress(progress: Float?): SendProgress {
    var latest by remember { mutableFloatStateOf(progress ?: 0f) }
    if (progress != null) latest = progress
    val fraction = animateFloatAsState(
        latest, tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing), label = "sendFraction"
    )
    val presence = animateFloatAsState(
        if (progress != null) 1f else 0f, tween(BitchatMotion.EMPHASIZED_MS), label = "sendPresence"
    )
    return remember { SendProgress(fraction, presence) }
}
