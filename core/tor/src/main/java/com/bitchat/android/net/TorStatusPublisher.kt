package com.bitchat.android.net

import com.bitchat.android.net.ArtiTorManager.TorState
import com.bitchat.android.net.ArtiTorManager.TorStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Holds the [TorStatus] that the app sees. */
internal class TorStatusPublisher {
    private val _flow = MutableStateFlow(
        TorStatus(
            mode = TorMode.OFF,
            running = false,
            bootstrapPercent = 0,
            state = TorState.OFF
        )
    )

    val flow: StateFlow<TorStatus> = _flow.asStateFlow()
    val current: TorStatus get() = _flow.value

    fun update(change: (TorStatus) -> TorStatus) = _flow.update(change)

    /** Publishes that Tor carries no traffic. Without a [mode] the published one stays. */
    fun publishNotRunning(state: TorState, socksPort: Int? = null, mode: TorMode? = null) = update {
        it.copy(
            mode = mode ?: it.mode,
            running = false,
            bootstrapPercent = 0,
            state = state,
            socksPort = socksPort
        )
    }

    /** Returns once Tor runs, or once it is clear that this start has ended without success. */
    suspend fun awaitBootstrapEnd() {
        val current = current
        if (!current.running) return
        if (current.bootstrapPercent >= 100 && current.state == TorState.RUNNING) return
        while (true) {
            val s = _flow.first {
                (it.bootstrapPercent >= 100 && it.state == TorState.RUNNING) ||
                        !it.running ||
                        it.state == TorState.ERROR
            }
            if (!s.running || s.state == TorState.ERROR) return
            if (s.bootstrapPercent >= 100 && s.state == TorState.RUNNING) return
        }
    }
}
