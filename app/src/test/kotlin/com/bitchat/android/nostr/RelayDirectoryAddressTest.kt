package com.bitchat.android.nostr

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayDirectoryAddressTest {
    private fun assertRejectedBetweenValidRows(address: String) {
        val csv = "Relay URL,Latitude,Longitude\n" +
            "first.example,1,2\n$address,3,4\nlast.example:8443,5,6\n"
        val entries = RelayDirectory.parseCsv(ByteArrayInputStream(csv.toByteArray()))
        assertEquals(address, listOf("wss://first.example", "wss://last.example:8443"), entries.map { it.url })
        assertEquals(listOf(1.0 to 2.0, 5.0 to 6.0), entries.map { it.latitude to it.longitude })
    }

    @Test
    fun `rejects paths and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("wss://relay.example/a")
    }

    @Test
    fun `rejects nonsecure websocket schemes and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("ws://relay.example:80")
    }

    @Test
    fun `rejects http schemes and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("http://relay.example")
    }

    @Test
    fun `rejects userinfo and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("wss://user@relay.example")
    }

    @Test
    fun `rejects queries and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("wss://relay.example?query=1")
    }

    @Test
    fun `rejects fragments and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("wss://relay.example#fragment")
    }

    @Test
    fun `rejects nonnumeric ports and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("wss://relay.example:invalid")
    }

    @Test
    fun `rejects zero ports and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("wss://relay.example:0")
    }

    @Test
    fun `rejects ports above range and preserves neighboring rows`() {
        assertRejectedBetweenValidRows("wss://relay.example:65536")
    }

    @Test
    fun `secure schemes and bare hosts retain endpoint normalization`() {
        for (address in listOf("relay.example", "wss://RELAY.example:443/", "https://relay.example/")) {
            assertEquals(address, "relay.example", RelayDirectory.canonicalHost(address))
        }
        for (port in listOf(1, 8443, 65535)) {
            assertEquals("relay.example:$port", RelayDirectory.canonicalHost("wss://relay.example:$port/"))
        }
    }

    @Test
    fun `rejects oversized labels and hostnames at exact DNS limits`() {
        val maxLabel = "a".repeat(63) + ".example"
        val overLabel = "a".repeat(64) + ".example"
        val maxHost = listOf("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(61)).joinToString(".")
        val overHost = listOf("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(62)).joinToString(".")
        assertEquals(253, maxHost.length)
        assertEquals(254, overHost.length)
        assertEquals(maxLabel, RelayDirectory.canonicalHost(maxLabel))
        assertEquals(maxHost, RelayDirectory.canonicalHost(maxHost))
        assertRejectedBetweenValidRows(overLabel)
        assertRejectedBetweenValidRows(overHost)
    }

    @Test
    fun `rejects ASCII control characters without stripping them`() {
        for (bad in listOf("\u001Frelay.example", "relay.example\u001F", "\u0007relay.example", "relay\u0000.example")) {
            assertEquals(bad, "", RelayDirectory.canonicalHost(bad))
            assertRejectedBetweenValidRows(bad)
        }
    }

    @Test
    fun `parseCsv enforces finite inclusive coordinate bounds`() {
        for (coords in listOf(
            "NaN,0", "Infinity,0", "-Infinity,0",
            "0,NaN", "0,Infinity", "0,-Infinity",
            "90.1,0", "-90.1,0", "0,180.1", "0,-180.1"
        )) {
            val csv = "Relay URL,Latitude,Longitude\n" +
                "first.example,1,2\nbad.example,$coords\nlast.example:8443,5,6\n"
            val entries = RelayDirectory.parseCsv(ByteArrayInputStream(csv.toByteArray()))
            assertEquals(coords, listOf("wss://first.example", "wss://last.example:8443"), entries.map { it.url })
        }
        val boundaryCsv = "Relay URL,Latitude,Longitude\n" +
            "north-west.example,90.0,-180.0\n" +
            "south-east.example,-90.0,180.0\n"
        val accepted = RelayDirectory.parseCsv(ByteArrayInputStream(boundaryCsv.toByteArray()))
        assertEquals(listOf("wss://north-west.example", "wss://south-east.example"), accepted.map { it.url })
    }

    @Test
    fun `shared address parity vectors match canonicalHost`() {
        val text = requireNotNull(
            RelayDirectoryAddressTest::class.java.getResourceAsStream("/contracts/relay-selection-v1/addresses.tsv")
        ).bufferedReader().use { it.readText() }
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        assertEquals("id\tinput\texpected", lines.first())
        assertTrue("Expected address parity vectors", lines.size > 1)
        val ids = mutableSetOf<String>()
        for (line in lines.drop(1)) {
            val fields = line.split('\t')
            assertEquals("Malformed vector: $line", 3, fields.size)
            assertTrue("Blank vector ID: $line", fields[0].isNotBlank())
            assertTrue("Empty vector input: $line", fields[1].isNotEmpty())
            assertTrue("Blank vector expectation: $line", fields[2].isNotBlank())
            assertTrue("Duplicate vector ID: ${fields[0]}", ids.add(fields[0]))
            val expected = if (fields[2] == "-") "" else fields[2]
            assertEquals(fields[0], expected, RelayDirectory.canonicalHost(fields[1]))
        }
    }

    @Test
    fun `disallowed remote host covers local names and non-global legacy IPv4`() {
        for (disallowed in listOf(
            "localhost", "localhost.", "sub.localhost", "relay.local", "relay.internal", "relay.home.arpa",
            "0.0.0.0", "0.0.0.0x1", "127.0.0.1", "0x7f000001", "2130706433", "0177.0.0.1",
            "127.1", "127.0.0.0x1", "10.0.0.0x1", "100.64.0.0x1", "169.254.0xa9fe",
            "172.16.0.0x1", "192.0.0.0x1", "192.0.2.0x1", "192.168.0.0x1",
            "198.18.0.0x1", "198.51.100.0x1", "203.0.113.0x1", "224.0.0.0x1", "240.0.0.0x1"
        )) {
            assertTrue("Expected disallowed: $disallowed", RelayDirectory.isDisallowedRemoteHost(disallowed))
        }
        for (allowed in listOf("relay.example", "0x-relay.example", "1.1.1.1", "1.1.1.0x1")) {
            assertFalse("Expected allowed: $allowed", RelayDirectory.isDisallowedRemoteHost(allowed))
        }
    }
}
