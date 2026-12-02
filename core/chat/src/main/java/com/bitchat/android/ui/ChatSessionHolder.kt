package com.bitchat.android.ui

import com.bitchat.android.di.ChatSessionBuilderEntryPoint
import com.bitchat.android.di.ChatSessionComponent
import com.bitchat.android.identity.scope.IdentityHolder
import com.bitchat.android.identity.scope.entryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Owns the current [ChatSessionComponent]. It is built from the current identity on the first read
 * and ended when the retained lifecycle clears, which is the person leaving the app, or when a
 * panic calls [end].
 *
 * Reads, [end] and [replace] share one lock, so a reader never sees a session that is being ended.
 */
@ActivityRetainedScoped
class ChatSessionHolder @Inject constructor(
    private val identity: IdentityHolder,
    lifecycle: ActivityRetainedLifecycle,
    private val ender: ChatSessionEnder,
) {
    private val lock = Any()
    private var session: ChatSessionComponent? = null
    private var builtFromIdentity = 0
    private var sessionsBuilt = 0
    private var cleared = false
    private var heldBack = false
    private val _generation = MutableStateFlow(0)

    /**
     * Counts the sessions built after the first; it changes once the next session exists. A holder
     * builds a second session only around a panic, which ends the process: leaving the app clears
     * the retained lifecycle, and the next Activity gets a new holder.
     */
    val generation: StateFlow<Int> = _generation

    init {
        lifecycle.addOnClearedListener { onCleared() }
    }

    /**
     * The current session, built if there is none or if the identity it came from has ended.
     *
     * After the retained lifecycle cleared this is the ended session, built and ended on the spot
     * if none existed. A late callback into a retained object keeps working on that dead session,
     * as it worked on a cancelled retained object, and no live session outlasts the lifecycle.
     *
     * While the identity is ending, a holder that has no live session gets one that has already
     * ended, the same way: reopening the app during a wipe starts nothing on the identity being
     * wiped. It gives way to a live session on the first read after the wipe finished.
     */
    val current: ChatSessionComponent
        get() = synchronized(lock) {
            val built = session
            val onThisIdentity = built != null && builtFromIdentity == identity.generation.value
            when {
                cleared -> built ?: build().also(ender::end)
                identity.ending.value -> if (onThisIdentity) built!! else buildHeldBack()
                onThisIdentity && !heldBack -> built!!
                else -> {
                    endCurrent()
                    build()
                }
            }
        }

    /** Ends the session if one is live. The next read builds a new one. */
    fun end() = synchronized(lock) {
        if (!cleared) endCurrent()
    }

    /**
     * Ends the session if one is live, builds the next from the current identity and returns true.
     * Once the retained lifecycle has cleared nobody is left to use a session, so it builds nothing
     * and returns false.
     */
    fun replace(): Boolean = synchronized(lock) {
        if (cleared) return false
        endCurrent()
        build()
        true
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
    }

    private fun buildHeldBack(): ChatSessionComponent {
        endCurrent()
        return build().also {
            heldBack = true
            ender.end(it)
        }
    }

    private fun build(): ChatSessionComponent {
        // Read before the identity: if the identity changed in between, the session looks older
        // than it is and the next read rebuilds it. The other order would pin it to an ended identity.
        val generation = identity.generation.value
        val built = identity.entryPoint<ChatSessionBuilderEntryPoint>().chatSessionBuilder().build()
        session = built
        builtFromIdentity = generation
        heldBack = false
        if (sessionsBuilt++ > 0) _generation.value += 1
        return built
    }
}

/** Ends a session: [ChatSessionHolder] calls it on the session it is retiring. */
fun interface ChatSessionEnder {
    fun end(component: ChatSessionComponent)
}

/** Reads [T], an `@EntryPoint @InstallIn(ChatSessionComponent::class)` interface, from the current session. */
inline fun <reified T : Any> ChatSessionHolder.entryPoint(): T = EntryPoints.get(current, T::class.java)
