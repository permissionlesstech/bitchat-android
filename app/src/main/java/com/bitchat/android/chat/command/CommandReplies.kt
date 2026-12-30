package com.bitchat.android.chat.command

import com.bitchat.android.R
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.language.AppStrings
import com.bitchat.android.util.RtlBidiHelper.isolateLtr

/** Answers a command in the chat it was typed in. */
internal class CommandReplies(
    private val messageManager: MessageManager,
    private val strings: AppStrings
) {
    fun reply(text: String) = messageManager.addSystemMessageToActiveTimeline(text)

    /** What to type stays as it is in every language; only the word before it changes. */
    fun replyUsage(syntax: String) = reply(strings.get(R.string.cmd_usage, isolateLtr(syntax)))
}
