package com.bitchat.android.sync

import kotlinx.coroutines.CompletableDeferred

/**
 * Work, such as a retiring manager's last archive write, that has to finish before this manager
 * touches the archive file. Each registered action runs once; everyone waiting waits for it.
 */
internal class GossipArchivePrerequisite {
    private val lock = Any()
    private var pending: (suspend () -> Unit)? = null
    private var inFlight: CompletableDeferred<Unit>? = null

    fun add(prerequisite: suspend () -> Unit) {
        synchronized(lock) {
            val existing = pending
            pending = if (existing == null) {
                prerequisite
            } else {
                {
                    existing()
                    prerequisite()
                }
            }
        }
    }

    suspend fun await() {
        while (true) {
            val action: Pair<suspend () -> Unit, CompletableDeferred<Unit>>?
            val running: CompletableDeferred<Unit>?
            synchronized(lock) {
                running = inFlight
                if (running == null) {
                    val prereq = pending
                    if (prereq != null) {
                        pending = null
                        val deferred = CompletableDeferred<Unit>()
                        inFlight = deferred
                        action = prereq to deferred
                    } else {
                        action = null
                    }
                } else {
                    action = null
                }
            }
            if (running != null) {
                running.await()
                continue
            }
            if (action == null) return
            try {
                action.first.invoke()
            } finally {
                action.second.complete(Unit)
                synchronized(lock) {
                    if (inFlight === action.second) {
                        inFlight = null
                    }
                }
            }
        }
    }
}
