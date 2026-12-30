package com.bitchat.android.chat.media

import com.bitchat.android.model.BitchatMessage

/** Which failed media messages are being sent again, by the path of their file. */
internal class RetriedMediaMessages {
    /** Failed messages being sent again, by file path, until their replacement is on screen. */
    private val retriedMessages = mutableMapOf<String, BitchatMessage>()

    /** The files whose retry is running right now, so that a double tap sends one copy. */
    private val runningRetries = mutableSetOf<String>()

    /** Returns false if this file is being retried already. */
    fun start(filePath: String, message: BitchatMessage): Boolean = synchronized(retriedMessages) {
        if (!runningRetries.add(filePath)) return@synchronized false
        retriedMessages[filePath] = message
        true
    }

    /** Like [start], for a public message, whose replacement is told directly what it replaces. */
    fun startPublic(filePath: String): Boolean =
        synchronized(retriedMessages) { runningRetries.add(filePath) }

    fun finish(filePath: String, isWaiting: Boolean) {
        synchronized(retriedMessages) {
            runningRetries.remove(filePath)
            // A send that waits for the contact still has to replace the failed message.
            if (!isWaiting) retriedMessages.remove(filePath)
        }
    }

    fun finishPublic(filePath: String) {
        synchronized(retriedMessages) { runningRetries.remove(filePath) }
    }

    operator fun contains(filePath: String): Boolean =
        synchronized(retriedMessages) { filePath in retriedMessages }

    operator fun get(filePath: String): BitchatMessage? =
        synchronized(retriedMessages) { retriedMessages[filePath] }

    /** Hands over the message that the copy now being sent takes the place of. */
    fun take(filePath: String): BitchatMessage? =
        synchronized(retriedMessages) { retriedMessages.remove(filePath) }

    fun clear() {
        synchronized(retriedMessages) { retriedMessages.clear() }
    }
}
