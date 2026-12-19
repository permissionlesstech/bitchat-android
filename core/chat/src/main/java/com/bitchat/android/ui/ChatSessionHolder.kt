package com.bitchat.android.ui

import com.bitchat.android.di.ChatSessionBuilderEntryPoint
import com.bitchat.android.di.ChatSessionComponent
import com.bitchat.android.identity.scope.IdentityHolder
import com.bitchat.android.identity.scope.entryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/**
 * Owns the current [ChatSessionComponent]. It is built from the identity on the first read and
 * ended when the retained lifecycle clears, which is the person leaving the app, or when a panic
 * calls [end].
 *
 * Reads and [end] share one lock, so a reader never sees a session that is being ended.
 */
@ActivityRetainedScoped
class ChatSessionHolder @Inject constructor(
    private val identity: IdentityHolder,
    lifecycle: ActivityRetainedLifecycle,
    private val ender: ChatSessionEnder,
) {
    private val lock = Any()
    private var session: ChatSessionComponent? = null
    private var cleared = false
    private var heldBack = false

    init {
        lifecycle.addOnClearedListener { onCleared() }
    }

    /**
     * The current session, built if there is none.
     *
     * After the retained lifecycle cleared this is the ended session, built and ended on the spot
     * if none existed. A late callback into a retained object keeps working on that dead session,
     * as it worked on a cancelled retained object, and no live session outlasts the lifecycle.
     *
     * While the identity is ending, a holder that has no session gets one that has already ended,
     * the same way: reopening the app during a panic's wipe starts nothing on the identity being
     * wiped. It stays that holder's session; the panic ends the process.
     */
    val current: ChatSessionComponent
        get() = synchronized(lock) {
            val built = session
            when {
                cleared -> built ?: build().also(ender::end)
                built != null -> built
                identity.ending.value -> build().also {
                    heldBack = true
                    ender.end(it)
                }
                else -> build()
            }
        }

    /** Ends the session if one is live. */
    fun end() = synchronized(lock) {
        if (!cleared) endCurrent()
    }

    private fun onCleared() = synchronized(lock) {
        cleared = true
        session?.let(ender::end)
    }

    /** Forgets the session before ending it, so an ender that throws cannot leave it current. */
    private fun endCurrent() {
        val old = session ?: return
        session = null
        if (!heldBack) ender.end(old)
        heldBack = false
    }

    private fun build(): ChatSessionComponent =
        identity.entryPoint<ChatSessionBuilderEntryPoint>().chatSessionBuilder().build().also { session = it }
}

/** Ends a session: [ChatSessionHolder] calls it on the session it is retiring. */
fun interface ChatSessionEnder {
    fun end(component: ChatSessionComponent)
}

/** Reads [T], an `@EntryPoint @InstallIn(ChatSessionComponent::class)` interface, from the current session. */
inline fun <reified T : Any> ChatSessionHolder.entryPoint(): T = EntryPoints.get(current, T::class.java)
