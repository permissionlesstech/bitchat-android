package com.bitchat.android.net

/** Lines in the shape that the pinned Arti build hands to its log callback, without real hosts. */
internal object ArtiLogLines {
    const val SOCKS_FUNCTIONAL = "Sufficiently bootstrapped; system SOCKS now functional"
    const val GUARD_USABLE = "We have found that guard [scrubbed] is usable."

    /** Every attempt starts with this line and ends with exactly one of the outcomes below. */
    fun started(host: String = "relay.example") = "SOCKS5 CONNECT to $host:443"

    const val CONNECTED = "Tor connection established to relay.example:443"

    val REFUSED_BY_DESTINATION = endCell("CONNECTREFUSED")

    const val EXIT_TIMEOUT = "ERROR: Failed to connect through Tor: Error { detail: ExitTimeout }"

    const val CIRCUIT_COLLAPSED =
        "ERROR: Failed to connect through Tor: Error { detail: StreamFailed { kind: \"data\", " +
            "cause: Protocol { action: \"begin stream\", peer: None, error: CircuitClosed, " +
            "unique_id: Some(UniqId { chan: 1, circ: 2 }) } } }"

    /** The shape reported in issue #610. */
    val NO_CIRCUIT = obtainExitCircuit(
        "PendingFailed(Channel { peer: [scrubbed], cause: ChanTimeout { peer: [scrubbed] } })",
        "RequestTimeout"
    )

    val NO_EXIT_FOR_PORT = obtainExitCircuit(
        "NoRelay { path_kind: \"exit circuit\", role: \"final hop\", problem: \"synthetic\" }"
    )

    /** Follows every failed connect and repeats its error. */
    const val NO_CIRCUIT_ECHO =
        "ERROR: SOCKS connection error: tor: error connecting to Tor: " +
            "Failed to obtain exit circuit for ports [scrubbed]"

    fun endCell(reason: String) =
        "ERROR: Failed to connect through Tor: Error { detail: StreamFailed { kind: \"data\", " +
            "cause: Protocol { action: \"begin stream\", peer: None, " +
            "error: EndReceived(EndReason($reason)), " +
            "unique_id: Some(UniqId { chan: 1, circ: 2 }) } } }"

    private fun obtainExitCircuit(vararg attempts: String) =
        "ERROR: Failed to connect through Tor: Error { detail: ObtainExitCircuit { " +
            "exit_ports: [scrubbed], cause: RequestFailed(RetryError { " +
            "doing: \"find or build a tunnel\", errors: [" +
            attempts.withIndex().joinToString { (i, error) ->
                "(Single(${i + 1}), $error, Instant { tv_sec: 1, tv_nsec: 0 })"
            } +
            "], n_errors: ${attempts.size}, first_error_at: None }) } }"
}
