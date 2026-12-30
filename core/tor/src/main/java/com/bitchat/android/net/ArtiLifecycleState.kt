package com.bitchat.android.net

/**
 * What [ArtiTorManager] is doing with Arti. Only the code that starts and stops Arti changes it,
 * and those calls have taken effect once they return. Arti's log adds how far a start has got.
 */
internal enum class ArtiLifecycleState {
    STOPPED,

    STARTING,
    RUNNING,

    /** The start failed, and the next attempt is planned. */
    FAILED,
    STOPPING;

    val isUp: Boolean get() = this == STARTING || this == RUNNING
}
