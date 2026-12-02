package com.bitchat.android.identity.scope

import com.bitchat.android.panic.PanicMarker
import dagger.hilt.EntryPoints
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Owns the process's current [IdentityComponent]. It is built on the first read and the same one
 * is returned afterwards. A panic ends it with [end] and then ends the process; no read builds
 * another while the panic marker is pending, which it is from the start of a panic on.
 *
 * Reads, [end] and [replace] share one lock, so a reader never sees a component that is being ended.
 *
 * [replace], [cancelEnding] and a [generation] that moves are from when a panic went on under a
 * new identity in the same process. Nothing in the app reaches them now; tests do.
 */
@Singleton
class IdentityHolder @Inject constructor(
    private val builder: Provider<IdentityComponentBuilder>,
    private val ender: IdentityEnder,
    private val marker: PanicMarker,
) {
    private val lock = Any()
    private var component: IdentityComponent? = null
    private var replacementOwed = false
    private val _generation = MutableStateFlow(0)
    private val _ending = MutableStateFlow(false)

    /**
     * Counts the identities built after another ended. In the app it stays 0: a panic ends the
     * process, and the next one starts again at 0.
     */
    val generation: StateFlow<Int> = _generation

    /**
     * True from when a panic starts on this identity. Nothing new should start on an identity
     * while this is set, because it is being wiped. [end] leaves it set, since no identity follows
     * in this process; an identity that is built starts with it off.
     */
    val ending: StateFlow<Boolean> = _ending

    val current: IdentityComponent
        get() = synchronized(lock) { component ?: buildNext() }

    /** Says that this identity is being wiped. */
    fun beginEnding() {
        _ending.value = true
    }

    /** Takes [beginEnding] back. No panic does: every one ends the identity and the process. */
    fun cancelEnding() {
        _ending.value = false
    }

    /**
     * Ends the current identity if one was built and runs [wipe] while none exists. No identity is
     * built afterwards: the caller has set the panic marker, which every build checks, and ends
     * the process next.
     *
     * Reads and this call share one lock, so a reader waits for the wipe and then finds the
     * marker. [wipe] runs whatever the teardown did, and the names of the teardown cleanups that
     * failed are returned.
     *
     * [wipe] must not read the identity, directly or through anything that does: the lock is
     * reentrant, so the read would run in the middle of the wipe.
     */
    fun end(wipe: () -> Unit): List<String> = synchronized(lock) {
        val old = component
        replacementOwed = true
        val failed = try {
            if (old == null) emptyList() else ender.end(old)
        } catch (e: Exception) {
            listOf("identity teardown (${e.javaClass.simpleName})")
        } finally {
            component = null
        }
        wipe()
        failed
    }

    /**
     * Not called by the app: a panic uses [end] and builds no identity in its process.
     *
     * Ends the current identity if one was built, runs [wipe] while no identity exists, and builds
     * the next one only if [wipe] returned true and no cleanup failed. Otherwise nothing is current
     * and [Replaced.built] is false: the next read builds an identity, unless a panic marker is
     * still pending, in which case it throws.
     *
     * Reads and this call share one lock, so a reader waits for the wipe and then gets the new
     * identity. A failed cleanup never stops [wipe]. If [wipe] or the build throws, nothing ended
     * stays current, and [generation] moves only once an identity is built after this.
     *
     * [wipe] must not read the identity, directly or through anything that does: the lock is
     * reentrant, so a read inside it would build an identity in the middle of the wipe. A [wipe]
     * that returns false must leave the panic marker set, since only the marker stops the next
     * read from building over storage the wipe did not confirm.
     */
    fun replace(wipe: () -> Boolean): Replaced = synchronized(lock) {
        val old = component
        replacementOwed = true
        val failed = try {
            if (old == null) emptyList() else ender.end(old)
        } finally {
            component = null
            _ending.value = false
        }
        val wiped = wipe()
        val built = wiped && failed.isEmpty()
        if (built) buildNext()
        Replaced(failed, built)
    }

    private fun buildNext(): IdentityComponent {
        check(!marker.pending) { "identity wipe pending" }
        val built = builder.get().build()
        component = built
        _ending.value = false
        if (replacementOwed) {
            replacementOwed = false
            _generation.value += 1
        }
        return built
    }
}

/** What [IdentityHolder.replace] did: the teardown cleanups that failed, and whether the next identity was built. */
data class Replaced(val failedCleanups: List<String>, val built: Boolean)

/** Reads [T], an `@EntryPoint @InstallIn(IdentityComponent::class)` interface, from the current identity. */
inline fun <reified T : Any> IdentityHolder.entryPoint(): T = EntryPoints.get(current, T::class.java)
