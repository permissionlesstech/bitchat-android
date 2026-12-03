package com.bitchat.android.identity.scope

import com.bitchat.android.panic.PanicMarker
import dagger.hilt.EntryPoints
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Owns the process's [IdentityComponent]. It is built on the first read and the same one is
 * returned afterwards. A panic ends it with [end] and then ends the process; no read builds
 * another while the panic marker is pending, which it is from the start of a panic on. The next
 * process builds its own.
 *
 * Reads and [end] share one lock, so a reader never sees a component that is being ended.
 */
@Singleton
class IdentityHolder @Inject constructor(
    private val builder: Provider<IdentityComponentBuilder>,
    private val ender: IdentityEnder,
    private val marker: PanicMarker,
) {
    private val lock = Any()
    private var component: IdentityComponent? = null
    private val _ending = MutableStateFlow(false)

    /**
     * True from when a panic starts on this identity. Nothing new should start on an identity
     * while this is set, because it is being wiped. [end] leaves it set, since no identity follows
     * in this process; an identity that is built starts with it off.
     */
    val ending: StateFlow<Boolean> = _ending

    val current: IdentityComponent
        get() = synchronized(lock) { component ?: build() }

    /** Says that this identity is being wiped. */
    fun beginEnding() {
        _ending.value = true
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

    private fun build(): IdentityComponent {
        check(!marker.pending) { "identity wipe pending" }
        val built = builder.get().build()
        component = built
        _ending.value = false
        return built
    }
}

/** Reads [T], an `@EntryPoint @InstallIn(IdentityComponent::class)` interface, from the current identity. */
inline fun <reified T : Any> IdentityHolder.entryPoint(): T = EntryPoints.get(current, T::class.java)
