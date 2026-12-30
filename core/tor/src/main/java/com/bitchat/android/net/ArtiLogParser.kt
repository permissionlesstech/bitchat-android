package com.bitchat.android.net

/** What a line of Arti's log says. */
internal sealed interface ArtiLogEvent {
    data class ConnectStarted(val destination: String) : ArtiLogEvent
    data class ConnectEnded(val outcome: TorConnectOutcome) : ArtiLogEvent
    data object StateFilesLocked : ArtiLogEvent
    data object SocksOpen : ArtiLogEvent
    data object GuardUsable : ArtiLogEvent
}

/** Finds the few lines in Arti's log that tell how Tor is doing. */
internal object ArtiLogParser {
    /** Returns null for a line that says nothing about the state of Tor. */
    fun parse(line: String): ArtiLogEvent? {
        TorConnectOutcome.startedDestination(line)?.let { return ArtiLogEvent.ConnectStarted(it) }
        TorConnectOutcome.fromLogLine(line)?.let { return ArtiLogEvent.ConnectEnded(it) }
        return when {
            line.contains("Another process has the lock on our state files", ignoreCase = true) ->
                ArtiLogEvent.StateFilesLocked

            line.contains("Sufficiently bootstrapped; system SOCKS now functional", ignoreCase = true) ->
                ArtiLogEvent.SocksOpen

            line.contains("We have found that guard [scrubbed] is usable.", ignoreCase = true) ->
                ArtiLogEvent.GuardUsable

            else -> null
        }
    }
}
