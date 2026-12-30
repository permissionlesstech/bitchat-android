package com.bitchat.android.chat

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * What is typed into the public chats but not sent yet: the mesh, a location channel or a `#channel`
 * each keep their own text, so that none of it ends up in front of another audience. Private chats
 * have their own composer and keep theirs in `ConversationListPreferences`.
 *
 * They belong to the chat session, so that text which could not be sent finds its way back even if
 * the screen was made again meanwhile. Like the public chats themselves, they live only as long as
 * the app's screen does, which saves them with [saver]. Used from the main thread only.
 */
@Stable
internal class TimelineDrafts {
    /** The one edited last is at the end. */
    private var drafts by mutableStateOf(emptyMap<String, TextFieldValue>())
    private var isUntouched = true

    operator fun get(composerKey: String): TextFieldValue = drafts[composerKey] ?: TextFieldValue("")

    operator fun set(composerKey: String, value: TextFieldValue) {
        isUntouched = false
        val others = drafts - composerKey
        drafts = if (value.text.isEmpty()) others else {
            (others.entries.toList().takeLast(MAX_DRAFTS - 1).associate { it.toPair() }) +
                (composerKey to value)
        }
    }

    /** Empties the field for a message on its way out and returns what was typed. */
    fun take(composerKey: String): String =
        this[composerKey].text.also { this[composerKey] = TextFieldValue("") }

    /** Returns [text] that could not be sent, in front of what was typed since. */
    fun putBack(composerKey: String, text: String) {
        this[composerKey] = this[composerKey].withTextBefore(text)
    }

    fun clear() {
        isUntouched = false
        drafts = emptyMap()
    }

    /**
     * Saves the drafts with the screen and brings them back once the app was closed by the system.
     * A screen that is only made again finds them here, newer than what it saved.
     */
    fun saver(): Saver<TimelineDrafts, Any> = listSaver(
        save = {
            drafts.flatMap { (key, value) ->
                listOf<Any>(key, value.text, value.selection.start, value.selection.end)
            }
        },
        restore = { saved ->
            if (isUntouched) {
                isUntouched = false
                drafts = saved.chunked(4).associate { (key, text, start, end) ->
                    key as String to TextFieldValue(text as String, TextRange(start as Int, end as Int))
                }
            }
            this
        }
    )

    companion object {
        const val MAX_DRAFTS = 20
    }
}

/** [text] on lines of its own above what is typed, with the cursor where it was in there. */
internal fun TextFieldValue.withTextBefore(text: String): TextFieldValue {
    if (text.isBlank()) return this
    if (this.text.isBlank()) return TextFieldValue(text, TextRange(text.length))
    val above = "$text\n"
    return TextFieldValue(
        text = above + this.text,
        selection = TextRange(selection.start + above.length, selection.end + above.length)
    )
}
