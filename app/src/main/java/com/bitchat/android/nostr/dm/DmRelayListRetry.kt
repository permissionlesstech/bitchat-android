package com.bitchat.android.nostr.dm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Retries the kind-10050 publication after an attempt no relay confirmed, so one rejection or
 * timeout does not leave the account's inbox list unpublished for the whole session.
 *
 * Waits [initialDelayMs] after the first failure and doubles the wait after each further one,
 * up to [maxDelayMs]. A confirmed publication or [cancel] resets the backoff.
 */
internal class DmRelayListRetry(
    private val scope: CoroutineScope,
    private val attempt: () -> Unit,
    private val initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS,
    private val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS
) {
    companion object {
        const val DEFAULT_INITIAL_DELAY_MS = 30_000L
        const val DEFAULT_MAX_DELAY_MS = 15 * 60_000L
    }

    private val lock = Any()
    private var nextDelayMs = initialDelayMs
    private var pending: Job? = null

    fun onResult(accepted: Boolean) {
        synchronized(lock) {
            pending?.cancel()
            pending = null
            if (accepted) {
                nextDelayMs = initialDelayMs
                return
            }
            val wait = nextDelayMs
            nextDelayMs = (wait * 2).coerceAtMost(maxDelayMs)
            pending = scope.launch {
                delay(wait)
                attempt()
            }
        }
    }

    fun cancel() {
        synchronized(lock) {
            pending?.cancel()
            pending = null
            nextDelayMs = initialDelayMs
        }
    }
}
