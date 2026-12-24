package com.bitchat.android.net

import com.bitchat.android.net.TorConnectOutcome.EXIT_ANSWERED
import com.bitchat.android.net.TorConnectOutcome.INCONCLUSIVE
import com.bitchat.android.net.TorConnectOutcome.NO_ANSWER
import com.bitchat.android.net.TorConnectOutcome.NO_CIRCUIT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorConnectOutcomeTest {

    @Test
    fun `an opened stream shows that an exit answered`() {
        assertEquals(EXIT_ANSWERED, TorConnectOutcome.fromLogLine(ArtiLogLines.CONNECTED))
    }

    @Test
    fun `a refusal sent by the exit shows that an exit answered`() {
        listOf("MISC", "CONNECTREFUSED", "RESOLVEFAILED", "TIMEOUT", "INTERNAL").forEach { reason ->
            assertEquals(reason, EXIT_ANSWERED, TorConnectOutcome.fromLogLine(ArtiLogLines.endCell(reason)))
        }
    }

    @Test
    fun `the outage reported in issue 610 is a missing circuit`() {
        assertEquals(NO_CIRCUIT, TorConnectOutcome.fromLogLine(ArtiLogLines.NO_CIRCUIT))
    }

    @Test
    fun `a request that gets nothing back is unanswered`() {
        listOf(ArtiLogLines.EXIT_TIMEOUT, ArtiLogLines.CIRCUIT_COLLAPSED).forEach { line ->
            assertEquals(line, NO_ANSWER, TorConnectOutcome.fromLogLine(line))
        }
    }

    @Test
    fun `a port that no exit allows says nothing about tor`() {
        assertEquals(INCONCLUSIVE, TorConnectOutcome.fromLogLine(ArtiLogLines.NO_EXIT_FOR_PORT))
    }

    @Test
    fun `the start of an attempt names its destination`() {
        assertEquals(
            "relay.example:443",
            TorConnectOutcome.startedDestination(ArtiLogLines.started("relay.example"))
        )
        assertNull(TorConnectOutcome.startedDestination(ArtiLogLines.CONNECTED))
    }

    @Test
    fun `an error that a later Arti might introduce is inconclusive`() {
        val line = "ERROR: Failed to connect through Tor: Error { detail: SomethingNew }"
        assertEquals(INCONCLUSIVE, TorConnectOutcome.fromLogLine(line))
    }

    @Test
    fun `one failed connect yields one outcome`() {
        assertNull(TorConnectOutcome.fromLogLine(ArtiLogLines.NO_CIRCUIT_ECHO))
    }

    @Test
    fun `lines that do not end a connect are ignored`() {
        listOf(
            ArtiLogLines.SOCKS_FUNCTIONAL,
            ArtiLogLines.GUARD_USABLE,
            ArtiLogLines.started(),
            "SOCKS connection closed for relay.example:443",
            "ERROR: SOCKS connection error: Invalid SOCKS handshake"
        ).forEach { line ->
            assertNull(line, TorConnectOutcome.fromLogLine(line))
        }
    }

    @Test
    fun `a hostname cannot imitate an outcome`() {
        assertNull(TorConnectOutcome.fromLogLine("SOCKS5 CONNECT to Tor connection established to :443"))
    }
}
