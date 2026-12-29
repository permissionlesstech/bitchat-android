package com.bitchat.android.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update

/** One line reported by Arti. [id] is unique for the lifetime of the process. */
data class TorLogLine(val id: Long, val timestampMs: Long, val text: String) {
    val isError: Boolean get() = text.startsWith(ERROR_PREFIX)

    private companion object {
        /** Prefix added by `log_error!` in `tools/arti-build/src/lib.rs`. */
        const val ERROR_PREFIX = "ERROR:"
    }
}

/**
 * The most recent [capacity] Arti log lines, for the debug screen.
 *
 * Held in memory only, because lines can name the hosts being contacted. Appending costs no list
 * copy: Arti logs several lines per SOCKS connection, and usually nobody is looking.
 */
class TorLog internal constructor(
    private val capacity: Int = 300,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val buffer = ArrayDeque<TorLogLine>(capacity)
    private var nextId = 0L
    private val revision = MutableStateFlow(0L)

    /** Oldest first. Bursts are merged, so observers see at most one list per [EMIT_INTERVAL_MS]. */
    val lines: Flow<List<TorLogLine>> = revision.transform {
        emit(snapshot())
        delay(EMIT_INTERVAL_MS)
    }

    fun snapshot(): List<TorLogLine> = synchronized(buffer) { buffer.toList() }

    fun clear() {
        synchronized(buffer) { buffer.clear() }
        revision.update { it + 1 }
    }

    internal fun append(text: String) {
        synchronized(buffer) {
            if (buffer.size == capacity) buffer.removeFirst()
            buffer.addLast(TorLogLine(id = nextId++, timestampMs = clock(), text = text))
        }
        revision.update { it + 1 }
    }

    private companion object {
        const val EMIT_INTERVAL_MS = 100L
    }
}
