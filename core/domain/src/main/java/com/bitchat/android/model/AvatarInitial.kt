package com.bitchat.android.model

import java.text.BreakIterator

/** The first character as people see it, so that a leading emoji stays whole. */
fun avatarInitial(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "#"
    val boundaries = BreakIterator.getCharacterInstance()
    boundaries.setText(trimmed)
    boundaries.first()
    val end = boundaries.next()
    return trimmed.substring(0, if (end == BreakIterator.DONE) trimmed.length else end).uppercase()
}
