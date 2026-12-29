package com.bitchat.android.ui.notices

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitchat.android.nostr.placefeed.PostExpiry

/**
 * The notice that is being written. Survives leaving the page. In memory only, and a panic wipe
 * clears it. Main thread only.
 */
@Stable
internal class NoticeDraft {
    var text by mutableStateOf("")
    var lifetime by mutableStateOf(DEFAULT_LIFETIME)
    var isUrgent by mutableStateOf(false)

    val canSend: Boolean get() = text.isNotBlank()

    fun clear() {
        text = ""
        lifetime = DEFAULT_LIFETIME
        isUrgent = false
    }

    companion object {
        val DEFAULT_LIFETIME = PostExpiry.HOURS_24

        /** Those a notice can have: it always expires. */
        val LIFETIMES = listOf(PostExpiry.HOURS_1, PostExpiry.HOURS_6, PostExpiry.HOURS_24, PostExpiry.DAYS_7)

        val current = NoticeDraft()
    }
}
