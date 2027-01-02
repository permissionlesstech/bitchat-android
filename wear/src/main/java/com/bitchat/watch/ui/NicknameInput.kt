package com.bitchat.watch.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

private const val NICKNAME_MAX_LENGTH = 24

/** What the nickname field keeps of an edit. */
internal fun limitNickname(edit: TextFieldValue): TextFieldValue {
    // Spaces stay while typing: trimming here would eat the one between two words. The screen
    // trims when the name is confirmed.
    if (edit.text.length <= NICKNAME_MAX_LENGTH) return edit
    val kept = edit.text.take(NICKNAME_MAX_LENGTH)
    return edit.copy(
        text = kept,
        selection = TextRange(
            edit.selection.start.coerceAtMost(kept.length),
            edit.selection.end.coerceAtMost(kept.length),
        ),
    )
}
