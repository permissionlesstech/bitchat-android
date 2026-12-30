package com.bitchat.android.ui.message

import com.bitchat.android.model.BitchatMessage

/**
 * What an open chat shows. Only the latest message of a chat is kept in memory while it is closed,
 * so its screen shows nothing until the history is read, and keeps the last full list while it
 * slides away. Without this, the messages jump around on the way in and out.
 */
internal class OpenTimeline {
    private var shown: List<BitchatMessage>? = null
    private var wasSelected = false

    /** The messages to draw, or null while the history is still being read. */
    fun update(live: List<BitchatMessage>, isLoaded: Boolean, isSelected: Boolean): List<BitchatMessage>? {
        if (isSelected) wasSelected = true
        val isLeaving = wasSelected && !isSelected
        if (!isLeaving && (isLoaded || shown != null)) shown = live
        return shown
    }
}
