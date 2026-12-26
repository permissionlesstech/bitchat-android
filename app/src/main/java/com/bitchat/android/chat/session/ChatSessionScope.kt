package com.bitchat.android.chat.session

import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Runs [send] and tells [onAccepted] exactly once whether the message was accepted. A send that
 * fails, or that the scope ends before or in the middle of, was not.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun CoroutineScope.launchSend(onAccepted: (Boolean) -> Unit, send: suspend () -> Boolean): Job =
    // Atomic, so that a send cancelled before its first step still gives an answer.
    launch(start = CoroutineStart.ATOMIC) {
        var accepted = false
        try {
            ensureActive()
            accepted = send()
        } finally {
            onAccepted(accepted)
        }
    }

/**
 * Retained coroutine scope shared by all collaborators within a single Activity chat session.
 * Survives configuration changes and cancels deterministically when the Activity's retained
 * component is cleared.
 */
@ActivityRetainedScoped
class ChatSessionScope private constructor(
    val scope: CoroutineScope,
    lifecycle: ActivityRetainedLifecycle?
) {
    private val cleared = AtomicBoolean(false)
    private val cleanupActions = CopyOnWriteArrayList<() -> Unit>()

    @Inject
    constructor(lifecycle: ActivityRetainedLifecycle) : this(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        lifecycle = lifecycle
    )

    init {
        lifecycle?.addOnClearedListener(::clear)
    }

    fun addOnCleared(action: () -> Unit) {
        if (cleared.get()) {
            runCatching(action)
        } else {
            cleanupActions.add(action)
        }
    }

    fun clear() {
        if (!cleared.compareAndSet(false, true)) return
        cleanupActions.forEach { action -> runCatching(action) }
        cleanupActions.clear()
        scope.cancel()
    }

    companion object {
        fun forTest(scope: CoroutineScope): ChatSessionScope =
            ChatSessionScope(scope = scope, lifecycle = null)
    }
}
