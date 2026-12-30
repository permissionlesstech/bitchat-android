package com.bitchat.android.ui.chat

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf

/**
 * What each timeline on screen tells the button that leads to its newest message. Kept apart, since
 * two are there while one conversation gives way to another, and either may be the one that stays.
 */
@Stable
internal class TimelineReports {
    private val scrolledUp = mutableStateMapOf<String, Boolean>()
    private val unseen = mutableStateMapOf<String, Int>()

    fun isScrolledUp(conversation: String): Boolean = scrolledUp[conversation] == true

    fun unseenCount(conversation: String): Int = unseen[conversation] ?: 0

    fun onScrolledUp(conversation: String, isUp: Boolean) {
        scrolledUp[conversation] = isUp
    }

    fun onUnseen(conversation: String, count: Int) {
        unseen[conversation] = count
    }

    fun forget(conversation: String) {
        scrolledUp.remove(conversation)
        unseen.remove(conversation)
    }
}
