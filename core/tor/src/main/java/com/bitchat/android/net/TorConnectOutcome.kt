package com.bitchat.android.net

/**
 * What one connect attempt says about Tor itself, as opposed to about the host it was aimed at.
 *
 * A failed connect is not a failed Tor. A relay that is down makes the exit send an END cell, and
 * that cell can only arrive over a working circuit, so the refusal proves that Tor is fine.
 */
internal enum class TorConnectOutcome {
    /** The far end of a circuit replied, whether it opened the stream or refused it. */
    EXIT_ANSWERED,

    /**
     * The request went out on an existing circuit and nothing came back. A dead circuit and a
     * destination that swallows packets look the same from here.
     */
    NO_ANSWER,

    /** Arti used up its own retries without getting a circuit to any exit. */
    NO_CIRCUIT,

    /** The attempt never got as far as testing Tor, or failed in a way this app does not know. */
    INCONCLUSIVE;

    companion object {
        // Written by handle_socks_connection in tools/arti-build/src/lib.rs. Each attempt writes
        // one STARTED line and then one CONNECTED or FAILED line. Matched at the start of the line
        // because these lines quote a hostname chosen by the caller. The "SOCKS connection error"
        // line after a failure repeats the same error, and also covers local SOCKS mistakes, so it
        // is not an outcome of its own.
        private const val STARTED = "SOCKS5 CONNECT to "
        private const val CONNECTED = "Tor connection established to "
        private const val FAILED = "ERROR: Failed to connect through Tor: "

        // Debug names of arti_client::ErrorDetail, tor_circmgr::Error and tor_proto::Error in the
        // pinned Arti. An unknown name reads as INCONCLUSIVE, so a renamed error can hide an
        // outage but can never invent one.
        private const val EXIT_TIMEOUT = "Error { detail: ExitTimeout"
        private const val STREAM_FAILED = "Error { detail: StreamFailed {"
        private const val END_CELL = "error: EndReceived("
        private const val NO_EXIT_CIRCUIT = "Error { detail: ObtainExitCircuit {"

        // No relay in the directory fits the request, for example because no exit allows the port.
        // Arti says so before it touches the network.
        private const val NO_MATCHING_RELAY = "NoRelay {"

        /** The host and port of the attempt that [line] starts, or null for any other line. */
        fun startedDestination(line: String): String? =
            if (line.startsWith(STARTED)) line.substring(STARTED.length) else null

        /** The outcome reported by [line], or null when the line does not end a connect attempt. */
        fun fromLogLine(line: String): TorConnectOutcome? {
            if (line.startsWith(CONNECTED)) return EXIT_ANSWERED
            if (!line.startsWith(FAILED)) return null
            val error = line.substring(FAILED.length)
            return when {
                error.startsWith(STREAM_FAILED) -> if (END_CELL in error) EXIT_ANSWERED else NO_ANSWER
                error.startsWith(EXIT_TIMEOUT) -> NO_ANSWER
                error.startsWith(NO_EXIT_CIRCUIT) && NO_MATCHING_RELAY !in error -> NO_CIRCUIT
                else -> INCONCLUSIVE
            }
        }
    }
}
