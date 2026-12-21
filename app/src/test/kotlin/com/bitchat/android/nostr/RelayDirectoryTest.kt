package com.bitchat.android.nostr

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream

class RelayDirectoryTest {

    @Test
    fun normalizeRelayUrl_lowercasesAndStripsDefaultPortAndTrailingSlash() {
        assertEquals("wss://relay.example.com", RelayDirectory.normalizeRelayUrl("Relay.Example.com:443/"))
        assertEquals("wss://relay.example.com", RelayDirectory.normalizeRelayUrl("WSS://RELAY.EXAMPLE.COM:443"))
        assertEquals("wss://relay.example.com:8443", RelayDirectory.normalizeRelayUrl("wss://relay.example.com:8443/"))
        assertEquals("ws://relay.example.com", RelayDirectory.normalizeRelayUrl("ws://relay.example.com:80/"))
        assertEquals("wss://relay.example.com/nostr/", RelayDirectory.normalizeRelayUrl("wss://relay.example.com/nostr/"))
        assertEquals("wss://rélay.example/Feed?channel=AbC", RelayDirectory.normalizeRelayUrl("WSS://Rélay.Example/Feed?channel=AbC"))
    }

    @Test
    fun parseCsv_deduplicatesEquivalentRelayUrls() {
        val csv = """
            Relay URL,Latitude,Longitude
            relay.example.com,37.77,-122.41
            wss://RELAY.EXAMPLE.COM:443/,37.77,-122.41
            relay.other.com,37.77,-122.41
        """.trimIndent()

        val parsed = RelayDirectory.parseCsv(ByteArrayInputStream(csv.toByteArray()))
        assertEquals(2, parsed.size)
        assertEquals(listOf("wss://relay.example.com", "wss://relay.other.com"), parsed.map { it.url })
    }

    @Test
    fun parseCsv_rejectsUnsafeAndNonPublicRelayUrls() {
        val csv = """
            Relay URL,Latitude,Longitude
            ws://insecure.example.com,37.77,-122.41
            http://127.0.0.1:8080,37.77,-122.41
            127.0.0.1,37.77,-122.41
            localhost,37.77,-122.41
            169.254.169.254,37.77,-122.41
            10.0.0.1,37.77,-122.41
            attacker.onion,37.77,-122.41
            user:pass@relay.example.com,37.77,-122.41
            relay.example.com?token=secret,37.77,-122.41
            relay.public.example,37.77,-122.41
        """.trimIndent()

        val parsed = RelayDirectory.parseCsv(ByteArrayInputStream(csv.toByteArray()))
        assertEquals(listOf("wss://relay.public.example"), parsed.map { it.url })
    }

    @Test
    fun parseCsv_acceptsBundledPublicRelayDirectoryAsset() {
        val csvFile = java.io.File("src/main/assets/nostr_relays.csv")
        val parsed = csvFile.inputStream().use { RelayDirectory.parseCsv(it) }
        assertEquals(345, parsed.size)
    }
}
