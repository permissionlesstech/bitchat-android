package com.bitchat.android.ui.message

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.chat.actionLineOf
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageRuns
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

    const val GROUPING_WINDOW_MS: Long = MessageRuns.WINDOW_MS

    /**
     * Whether [current] should be rendered as a continuation of [previous], hiding its sender
     * label.
     *
     * [previous] is the message immediately *before* [current] in chronological order. Note the
     * message list renders with `reverseLayout = true`, so callers must be careful to resolve
     * the chronological predecessor rather than the visually preceding item.
     */
    fun shouldGroup(previous: BitchatMessage?, current: BitchatMessage): Boolean {
        // App notices and action lines never participate in grouping in either direction: they are
        // narration, and folding a real message into them would attribute it to the app.
        if (previous == null || isNarration(previous) || isNarration(current)) return false
        return MessageRuns.isContinuation(previous, current)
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
