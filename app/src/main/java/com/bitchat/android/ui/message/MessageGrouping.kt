package com.bitchat.android.ui.message

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.chat.command.actionLineOf
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.theme.ChatVisualTokens

/**
 * Consecutive-message grouping for the chat surface.
 *
 * Suppresses the `@sender` label on runs of messages from the same author so the eye only has
 * to register a name when the speaker actually changes. Cards in a run sit tight together
 * ([GROUPED_SPACING]); a new speaker or time gap opens up with [NEW_GROUP_SPACING].
 */
object MessageGrouping {

    /** Space above the first message of a run (one that renders its sender label). */
    val NEW_GROUP_SPACING: Dp = ChatVisualTokens.PaperNewRunSpacing

    /** Space above a continuation message inside an existing run. */
    val GROUPED_SPACING: Dp = ChatVisualTokens.PaperGroupedSpacing

    /**
     * Messages further apart than this always start a new group, even from the same sender:
     * a reply an hour later is a new thought, not a continuation.
     */
    const val GROUPING_WINDOW_MS: Long = 5 * 60 * 1000L

    /**
     * Whether [current] should be rendered as a continuation of [previous], hiding its sender
     * label.
     *
     * [previous] is the message immediately *before* [current] in chronological order. Note the
     * message list renders with `reverseLayout = true`, so callers must be careful to resolve
     * the chronological predecessor rather than the visually preceding item.
     */
    fun shouldGroup(previous: BitchatMessage?, current: BitchatMessage): Boolean {
        if (previous == null) return false

        // App notices and action lines never participate in grouping in either direction: they are
        // narration, and folding a real message into them would attribute it to the app.
        if (isNarration(previous) || isNarration(current)) return false

        // Never group across the public/private boundary or between different channels.
        if (previous.isPrivate != current.isPrivate) return false
        if (previous.channel != current.channel) return false

        if (!isSameSender(previous, current)) return false

        val elapsed = current.timestamp.time - previous.timestamp.time
        return elapsed in 0..GROUPING_WINDOW_MS
    }

    /**
     * Identity comparison. Peer IDs are authoritative when both messages carry one, because two
     * different peers can share a nickname. Falls back to the display name (which includes the
     * `#abcd` suffix) when peer IDs are unavailable, e.g. for locally injected messages.
     */
    private fun isSameSender(previous: BitchatMessage, current: BitchatMessage): Boolean {
        val previousPeerID = previous.senderPeerID
        val currentPeerID = current.senderPeerID
        return if (previousPeerID != null && currentPeerID != null) {
            previousPeerID.equals(currentPeerID, ignoreCase = true)
        } else {
            previous.sender == current.sender
        }
    }

    private fun isNarration(message: BitchatMessage): Boolean =
        message.isAppNotice || actionLineOf(message) != null

    /** Top padding for a message given whether it continues the previous author's run. */
    fun topSpacingFor(isGrouped: Boolean, isFirstInList: Boolean): Dp = when {
        isFirstInList -> 0.dp
        isGrouped -> GROUPED_SPACING
        else -> NEW_GROUP_SPACING
    }
}
