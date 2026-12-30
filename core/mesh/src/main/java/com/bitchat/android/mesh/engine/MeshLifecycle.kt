package com.bitchat.android.mesh.engine

/**
 * Whether the mesh engine runs. Once terminated it never starts again, and nothing guarded by
 * [whileAlive] runs during or after termination.
 */
internal class MeshLifecycle {
    @Volatile
    var isActive = false
        private set

    @Volatile
    var isTerminated = false
        private set

    private val terminationLock = Any()

    /** False when the engine already runs or was terminated. */
    fun start(): Boolean = synchronized(terminationLock) {
        if (isTerminated || isActive) return false
        isActive = true
        return true
    }

    /** False when the engine was not running. */
    fun stop(): Boolean = synchronized(terminationLock) {
        if (!isActive) return false
        isActive = false
        return true
    }

    /** Ends the engine for good; [atomically] runs before any [whileAlive] block can. */
    fun terminate(atomically: () -> Unit = {}) {
        synchronized(terminationLock) {
            isTerminated = true
            isActive = false
            atomically()
        }
    }

    /**
     * Runs [block] unless the engine is terminated, and keeps termination waiting until it is
     * done, so a panic wipe cannot be followed by a late write.
     */
    fun whileAlive(block: () -> Unit) {
        synchronized(terminationLock) {
            if (!isTerminated) block()
        }
    }
}
