package com.bitchat.android.services.routing

import com.bitchat.android.util.AppConstants

/** A private message that waits to be sent or acknowledged. */
internal data class QueuedMessage(
    val content: String,
    val nickname: String,
    val messageID: String,
    val enqueuedAtMs: Long,
    val sendAttempts: Int = 0,
    val lastAttemptAtMs: Long = 0L,
    val lastSentViaNostr: Boolean = false
)

/** Decides when a message, a handshake or a save is tried again, and when a message expires. */
internal object OutboxRetryPolicy {
    private const val OUTBOX_MESSAGE_TTL_MS = AppConstants.Router.OUTBOX_MESSAGE_TTL_MS
    private const val OUTBOX_MAX_SEND_ATTEMPTS = AppConstants.Router.OUTBOX_MAX_SEND_ATTEMPTS
    private val OUTBOX_RETRY_BACKOFF_MS = AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS
    private val NOSTR_OUTBOX_RETRY_BACKOFF_MS = AppConstants.Router.NOSTR_OUTBOX_RETRY_BACKOFF_MS
    private val HANDSHAKE_RETRY_BACKOFF_MS = AppConstants.Router.HANDSHAKE_RETRY_BACKOFF_MS

    fun isDueForSend(entry: QueuedMessage, nowMs: Long, viaNostr: Boolean): Boolean {
        if (entry.sendAttempts == 0) return true
        if (entry.sendAttempts >= OUTBOX_MAX_SEND_ATTEMPTS) return false
        val useNostrBackoff = viaNostr && entry.lastSentViaNostr
        return nowMs - entry.lastAttemptAtMs >= retryBackoffMs(entry.sendAttempts, useNostrBackoff)
    }

    fun isExpired(entry: QueuedMessage, nowMs: Long): Boolean {
        if (nowMs - entry.enqueuedAtMs > OUTBOX_MESSAGE_TTL_MS) return true
        // Direct mesh retries expire after exhausting attempts + final ACK window; store-and-forward
        // Nostr messages remain eligible for late recipient ACKs until the full 24h outbox TTL.
        if (!entry.lastSentViaNostr &&
            entry.sendAttempts >= OUTBOX_MAX_SEND_ATTEMPTS &&
            nowMs - entry.lastAttemptAtMs >= retryBackoffMs(entry.sendAttempts, useNostrBackoff = false)
        ) {
            return true
        }
        return false
    }

    private fun retryBackoffMs(sendAttempts: Int, useNostrBackoff: Boolean): Long {
        if (sendAttempts <= 0) return 0L
        val schedule = if (useNostrBackoff) NOSTR_OUTBOX_RETRY_BACKOFF_MS else OUTBOX_RETRY_BACKOFF_MS
        val index = (sendAttempts - 1).coerceIn(0, schedule.lastIndex)
        return schedule[index]
    }

    fun persistenceRetryBackoffMs(attempts: Int): Long {
        val index = (attempts - 1).coerceIn(0, HANDSHAKE_RETRY_BACKOFF_MS.lastIndex)
        return HANDSHAKE_RETRY_BACKOFF_MS[index]
    }

    fun handshakeRetryBackoffMs(attempts: Int): Long =
        HANDSHAKE_RETRY_BACKOFF_MS[attempts.coerceAtMost(HANDSHAKE_RETRY_BACKOFF_MS.size - 1)]
}
