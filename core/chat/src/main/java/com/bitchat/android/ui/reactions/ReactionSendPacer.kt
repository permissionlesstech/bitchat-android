package com.bitchat.android.ui.reactions

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Spaces out repeats of the same reaction so each one reaches everyone.
 *
 * Location-channel events are timed in whole seconds, so adding and taking back a reaction
 * within one second would collapse into a single event and other people would miss the
 * removal. A repeat is therefore delayed until [intervalMs] after the previous send of the same
 * payload, never dropped: the last tap always wins.
 *
 * Use from one thread; the view model calls it on the main thread.
 */
class ReactionSendPacer(
    private val scope: CoroutineScope,
    private val intervalMs: Long = 1_000L,
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    /** When each payload may next go out. */
    private val nextSendAt = HashMap<String, Long>()

    fun submit(payload: String, send: () -> Unit) {
        val time = now()
        nextSendAt.values.removeAll { it <= time }
        val sendAt = maxOf(time, nextSendAt[payload] ?: time)
        nextSendAt[payload] = sendAt + intervalMs
        val wait = sendAt - time
        if (wait <= 0) {
            send()
        } else {
            scope.launch {
                delay(wait)
                send()
            }
        }
    }
}
