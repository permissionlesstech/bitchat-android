package com.bitchat.android.nostr.relay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class RelayDirectoryTest {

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
        val rows = csvFile.readLines().drop(1).count { it.isNotBlank() }
        // The list updates itself every week, so a stray unusable relay may not fail the build.
        assertTrue("$rows rows, ${parsed.size} parsed", parsed.size >= rows * 9 / 10)
    }
}
