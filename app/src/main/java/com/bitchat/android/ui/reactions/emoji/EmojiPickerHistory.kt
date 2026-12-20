package com.bitchat.android.ui.reactions.emoji

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * What the picker remembers: recently used emoji and the skin tone chosen for each emoji.
 *
 * Kept on this device only and erased by a panic wipe ([clearEmojiPickerHistory]).
 */
internal class EmojiPickerHistory(private val preferences: SharedPreferences) {

    /** Newest first. */
    fun recent(): List<String> =
        preferences.getString(KEY_RECENT, null)
            ?.split(SEPARATOR)
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    /** Records [emoji] as used, and its form as the one to show for [choice] from now on. */
    fun recordUse(emoji: String, choice: EmojiChoice?) {
        val recent = (listOf(emoji) + recent().filterNot { it == emoji }).take(MAX_RECENT)
        preferences.edit {
            putString(KEY_RECENT, recent.joinToString(SEPARATOR))
            if (choice != null && choice.variants.isNotEmpty()) {
                if (emoji == choice.emoji) remove(toneKey(choice)) else putString(toneKey(choice), emoji)
            }
        }
    }

    /** The form of [choice] this user last picked, or its default. */
    fun preferredForm(choice: EmojiChoice): String =
        if (choice.variants.isEmpty()) choice.emoji
        else preferences.getString(toneKey(choice), null)
            ?.takeIf { it in choice.variants }
            ?: choice.emoji

    private fun toneKey(choice: EmojiChoice) = KEY_TONE_PREFIX + choice.emoji

    companion object {
        /** Recently used shows at most two rows. */
        const val MAX_RECENT = 16
        private const val KEY_RECENT = "recent"
        private const val KEY_TONE_PREFIX = "tone:"
        private const val SEPARATOR = "\u001F"

        fun from(context: Context) = EmojiPickerHistory(
            context.getSharedPreferences(EMOJI_PICKER_PREFERENCES, Context.MODE_PRIVATE)
        )
    }
}

/** Forgets recently used emoji and skin tones. */
internal fun clearEmojiPickerHistory(context: Context): Boolean =
    context.getSharedPreferences(EMOJI_PICKER_PREFERENCES, Context.MODE_PRIVATE)
        .edit()
        .clear()
        .commit()

internal const val EMOJI_PICKER_PREFERENCES = "bitchat_emoji_picker"
