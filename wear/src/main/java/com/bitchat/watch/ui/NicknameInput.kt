package com.bitchat.watch.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** What the nickname field keeps of an edit. */
internal fun limitNickname(edit: TextFieldValue): TextFieldValue {
    val trimmed = edit.text.trim().take(24)
    return if (trimmed == edit.text) {
        edit
    } else {
        edit.copy(text = trimmed, selection = TextRange(trimmed.length))
    }
}
