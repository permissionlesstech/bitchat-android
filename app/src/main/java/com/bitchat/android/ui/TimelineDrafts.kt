package com.bitchat.android.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * What is typed into the public chats but not sent yet: Nearby, a location channel or a `#channel`
 * each keep their own text, so that none of it ends up in front of another audience. Private chats
 * have their own composer and keep theirs in `ConversationListPreferences`.
 *
 * Like the public chats themselves, it lives only as long as the app's screen does.
 */
@Stable
internal class TimelineDrafts private constructor(initial: Map<String, TextFieldValue>) {
    constructor() : this(emptyMap())

    /** The one edited last is at the end. */
    private var drafts by mutableStateOf(initial)

    operator fun get(composerKey: String): TextFieldValue = drafts[composerKey] ?: TextFieldValue("")

    operator fun set(composerKey: String, value: TextFieldValue) {
        val others = drafts - composerKey
        drafts = if (value.text.isEmpty()) others else {
            (others.entries.toList().takeLast(MAX_DRAFTS - 1).associate { it.toPair() }) +
                (composerKey to value)
        }
    }

    fun clear() {
        drafts = emptyMap()
    }

    companion object {
        const val MAX_DRAFTS = 20

        val Saver: Saver<TimelineDrafts, Any> = listSaver(
            save = { state ->
                state.drafts.flatMap { (key, value) ->
                    listOf<Any>(key, value.text, value.selection.start, value.selection.end)
                }
            },
            restore = { saved ->
                TimelineDrafts(
                    saved.chunked(4).associate { (key, text, start, end) ->
                        key as String to TextFieldValue(text as String, TextRange(start as Int, end as Int))
                    }
                )
            }
        )
    }
}
