package com.bitchat.android.net

/** What recent connects say about Tor's circuits. */
enum class TorCircuitHealth {
    /** Nothing speaks against Tor. */
    WORKING,

    /**
     * Something failed that Tor may be to blame for, and no exit has answered since. More attempts
     * are needed to tell a broken Tor from a broken destination.
     */
    IN_DOUBT,

    /** Nothing gets through to an exit. */
    FAILING
}
