package com.bitchat.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.ui.theme.BitchatMotion

/**
 * How many messages of others came in below what the reader has had on screen.
 *
 * @param lastSeenID the newest message that was ever on screen. Without it there is nothing to
 * count from: an emptied chat, or one so busy that it was dropped from memory meanwhile.
 */
internal fun countUnseenBelow(
    messages: List<BitchatMessage>,
    lastSeenID: String?,
    isOwn: (BitchatMessage) -> Boolean
): Int {
    var unseen = 0
    for (index in messages.indices.reversed()) {
        val message = messages[index]
        if (message.id == lastSeenID) return unseen
        if (message.sender != MessageReactionCodec.SYSTEM_SENDER && !isOwn(message)) unseen++
    }
    return 0
}

/**
 * [lastSeenID], or the message before it that is still there if it was removed, as when its sender
 * was blocked. What was read before must not count as news then.
 */
internal fun lastSeenStillThere(
    before: List<BitchatMessage>,
    now: List<BitchatMessage>,
    lastSeenID: String?
): String? {
    if (lastSeenID == null || now.asReversed().any { it.id == lastSeenID }) return lastSeenID
    val ids = now.mapTo(HashSet()) { it.id }
    return before.takeWhile { it.id != lastSeenID }.lastOrNull { it.id in ids }?.id ?: lastSeenID
}

/** Whether [candidateID] is in [messages] and newer than [lastSeenID]. */
internal fun isNewer(messages: List<BitchatMessage>, candidateID: String, lastSeenID: String?): Boolean {
    for (index in messages.indices.reversed()) {
        val id = messages[index].id
        if (id == lastSeenID) return false
        if (id == candidateID) return true
    }
    return false
}

/**
 * Floats over a conversation whose reader has scrolled up. Leads back to the newest message, and
 * says how many came in since.
 */
@Composable
internal fun ScrollToLatestButton(isVisible: Boolean, unseenCount: Int, onClick: () -> Unit) {
    AnimatedVisibility(
        visible = isVisible,
        // Short and eased: the button appears mid-scroll, so a slow entrance draws the eye
        // away from the messages the user is actually reading.
        enter = slideInVertically(
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            initialOffsetY = { it / 2 }
        ) + fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = slideOutVertically(
            animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
            targetOffsetY = { it / 2 }
        ) + fadeOut(tween(BitchatMotion.QUICK_MS))
    ) {
        val label = stringResource(R.string.cd_scroll_to_bottom)
        val news = if (unseenCount > 0) {
            "${stringResource(R.string.notification_new_messages)}: $unseenCount"
        } else {
            null
        }
        Box(
            // Room for the count, which sits on the upper edge of the disc.
            modifier = Modifier
                .padding(top = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            contentAlignment = Alignment.TopCenter
        ) {
            // A floating paper disc, lifted above the transcript by its shadow.
            PaperIconButton(
                icon = PaperIcons.ArrowDown,
                contentDescription = listOfNotNull(news, label).joinToString(". "),
                onClick = onClick,
                size = 44.dp,
                iconSize = 20.dp
            )
            PeerUnreadBadge(
                count = unseenCount,
                modifier = Modifier
                    .offset(y = (-6).dp)
                    // The button itself says it to a screen reader.
                    .clearAndSetSemantics { }
            )
        }
    }
}
