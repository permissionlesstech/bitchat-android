package com.bitchat.android.net

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Tells everything that uses the network that its connections belong to an old route. */
internal class TorRouteChanges {
    private val routeGenerationCounter = MutableStateFlow(0L)
    private val _routeChanges = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    /** Emits after every Tor route change and OkHttp client reset. */
    val events: SharedFlow<Unit> = _routeChanges.asSharedFlow()

    /** Monotonic epoch incremented synchronously before [events] emits. */
    val generation: StateFlow<Long> = routeGenerationCounter.asStateFlow()

    /**
     * Reset network connections after Tor state changes.
     * Rebuilds OkHttp clients and reconnects Nostr relays.
     */
    fun resetNetworkConnections() {
        try {
            OkHttpProvider.reset()
        } catch (_: Throwable) {
        }
        // Advance synchronously before notifying collectors so in-flight relay sends/connects
        // immediately observe the stale route generation and fail closed.
        routeGenerationCounter.update { it + 1L }
        _routeChanges.tryEmit(Unit)
    }
}
