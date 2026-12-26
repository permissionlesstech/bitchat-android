package com.bitchat.android.mesh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

data class TransferProgressEvent(
    val transferId: String,
    val sent: Int,
    val total: Int,
    val completed: Boolean,
    val failed: Boolean = false,
    /** No link took it, or not all of it. A broadcast still reaches those who come near and sync. */
    val unsent: Boolean = false
)

object TransferProgressManager {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val _events = MutableSharedFlow<TransferProgressEvent>(replay = 0, extraBufferCapacity = 32)
    val events: SharedFlow<TransferProgressEvent> = _events

    fun start(id: String, total: Int) { emit(id, 0, total, false) }
    fun progress(id: String, sent: Int, total: Int) { emit(id, sent, total, sent >= total) }
    fun complete(id: String, total: Int) { emit(id, total, total, true) }
    fun fail(id: String) { emit(id, 0, 0, done = true, failed = true) }

    fun unsent(id: String) { emit(id, 0, 0, done = false, unsent = true) }

    private fun emit(
        id: String, sent: Int, total: Int, done: Boolean, failed: Boolean = false, unsent: Boolean = false
    ) {
        scope.launch { _events.emit(TransferProgressEvent(id, sent, total, done, failed, unsent)) }
    }
}
