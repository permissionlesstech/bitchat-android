package com.bitchat.android.nostr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayDirectoryAddressTest {
    private fun assertInvalidDirectoryRejected(address: String) {
        val csv = "Relay URL,Latitude,Longitude\n" +
            "first.example,1,2\n$address,3,4\nlast.example:8443,5,6\n"
        val entries = RelayDirectory.validatedEntries(csv.toByteArray(), minimumEntries = 1)
        assertNull(address, entries)
    }

    @Test
    fun `rejects paths by rejecting the directory`() {
        assertInvalidDirectoryRejected("wss://relay.example/a")
    }

    @Test
    fun `rejects nonsecure websocket schemes by rejecting the directory`() {
        assertInvalidDirectoryRejected("ws://relay.example:80")
    }

    @Test
    fun `rejects http schemes by rejecting the directory`() {
        assertInvalidDirectoryRejected("http://relay.example")
    }

    @Test
    fun `rejects userinfo by rejecting the directory`() {
        assertInvalidDirectoryRejected("wss://user@relay.example")
    }

    @Test
    fun `rejects queries by rejecting the directory`() {
        assertInvalidDirectoryRejected("wss://relay.example?query=1")
    }

    @Test
    fun `rejects fragments by rejecting the directory`() {
        assertInvalidDirectoryRejected("wss://relay.example#fragment")
    }

    @Test
    fun `rejects nonnumeric ports by rejecting the directory`() {
        assertInvalidDirectoryRejected("wss://relay.example:invalid")
    }

    @Test
    fun `rejects zero ports by rejecting the directory`() {
        assertInvalidDirectoryRejected("wss://relay.example:0")
    }

    @Test
    fun `rejects ports above range by rejecting the directory`() {
        assertInvalidDirectoryRejected("wss://relay.example:65536")
    }

    @Test
    fun `secure schemes and bare hosts retain endpoint normalization`() {
        for (address in listOf("relay.example", "wss://RELAY.example:443/", "https://relay.example/")) {
            assertEquals(address, "relay.example", RelayDirectory.validatedDirectoryAddress(address))
        }
        for (port in listOf(1, 8443, 65535)) {
            assertEquals("relay.example:$port", RelayDirectory.validatedDirectoryAddress("wss://relay.example:$port/"))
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
        assertEquals(maxLabel, RelayDirectory.validatedDirectoryAddress(maxLabel))
        assertEquals(maxHost, RelayDirectory.validatedDirectoryAddress(maxHost))
        assertInvalidDirectoryRejected(overLabel)
        assertInvalidDirectoryRejected(overHost)
    }

    @Test
    fun `rejects ASCII control characters without stripping them`() {
        for (bad in listOf("\u001Frelay.example", "relay.example\u001F", "\u0007relay.example", "relay\u0000.example")) {
            assertNull(bad, RelayDirectory.validatedDirectoryAddress(bad))
            assertInvalidDirectoryRejected(bad)
        }
    }

    @Test
    fun `validatedEntries enforces finite inclusive coordinate bounds`() {
        for (coords in listOf(
            "NaN,0", "Infinity,0", "-Infinity,0",
            "0,NaN", "0,Infinity", "0,-Infinity",
            "90.1,0", "-90.1,0", "0,180.1", "0,-180.1"
        )) {
            val csv = "Relay URL,Latitude,Longitude\n" +
                "first.example,1,2\nbad.example,$coords\nlast.example:8443,5,6\n"
            assertNull(coords, RelayDirectory.validatedEntries(csv.toByteArray(), minimumEntries = 1))
        }
        val boundaryCsv = "Relay URL,Latitude,Longitude\n" +
            "north-west.example,90.0,-180.0\n" +
            "south-east.example,-90.0,180.0\n"
        val accepted = requireNotNull(RelayDirectory.validatedEntries(boundaryCsv.toByteArray(), minimumEntries = 1))
        assertEquals(listOf("wss://north-west.example", "wss://south-east.example"), accepted.map { it.url })
    }

    @Test
    fun `shared address parity vectors match validatedDirectoryAddress`() {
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
            val expected = if (fields[2] == "-") null else fields[2]
            assertEquals(fields[0], expected, RelayDirectory.validatedDirectoryAddress(fields[1]))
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
