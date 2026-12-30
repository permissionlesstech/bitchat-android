package com.bitchat.android.nostr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NostrRelayURLTest {

    @Test
    fun `bare hostname gets wss`() {
        assertEquals("wss://relay.example.com", NostrRelayURL.normalized("relay.example.com", "wss"))
    }

    @Test
    fun `https upgrades to wss and drops default port`() {
        assertEquals(
            "wss://relay.example.com",
            NostrRelayURL.normalized("https://Relay.Example.com:443")
        )
    }

    @Test
    fun `clearnet plaintext ws and http are rejected`() {
        assertNull(NostrRelayURL.normalized("http://relay.example.com:80"))
        assertNull(NostrRelayURL.normalized("http://relay.example.com"))
        assertNull(NostrRelayURL.normalized("ws://relay.example.com"))
        assertNull(NostrRelayURL.normalized("ws://relay.example.com:8080"))
        assertNull(NostrRelayURL.normalized("ws://fake.onion.example.com"))
        assertNull(NostrRelayURL.normalized("ws://.onion"))
    }

    @Test
    fun `plaintext ws and http are allowed for onion and loopback hosts`() {
        assertEquals(
            "ws://examplehiddenservice.onion",
            NostrRelayURL.normalized("http://ExampleHiddenService.onion:80")
        )
        assertEquals(
            "ws://examplehiddenservice.onion:8080",
            NostrRelayURL.normalized("ws://examplehiddenservice.onion:8080/")
        )
        assertEquals(
            "ws://localhost",
            NostrRelayURL.normalized("http://localhost:80")
        )
        assertEquals(
            "ws://localhost:7777",
            NostrRelayURL.normalized("ws://localhost:7777")
        )
        assertEquals(
            "ws://127.0.0.1:8080",
            NostrRelayURL.normalized("ws://127.0.0.1:8080")
        )
        assertEquals(
            "ws://[::1]",
            NostrRelayURL.normalized("http://[::1]:80")
        )
        assertEquals(
            "ws://[::1]:8080",
            NostrRelayURL.normalized("ws://[::1]:8080")
        )
    }

    @Test
    fun `credentials and fragments are rejected`() {
        assertNull(NostrRelayURL.normalized("wss://user:pass@relay.example.com"))
        assertNull(NostrRelayURL.normalized("wss://relay.example.com/#frag"))
    }

    @Test
    fun `lone slash path is stripped`() {
        assertEquals("wss://relay.example.com", NostrRelayURL.normalized("wss://relay.example.com/"))
    }

    @Test
    fun `non websocket schemes are rejected`() {
        assertNull(NostrRelayURL.normalized("ftp://relay.example.com"))
        assertNull(NostrRelayURL.normalized(""))
        assertNull(NostrRelayURL.normalized("   "))
    }

    @Test
    fun `non default port is kept`() {
        assertEquals(
            "wss://relay.example.com:8443",
            NostrRelayURL.normalized("wss://relay.example.com:8443")
        )
    }

    @Test
    fun `percent escaped path and query are preserved`() {
        assertEquals(
            "wss://relay.example.com/private%23relay",
            NostrRelayURL.normalized("wss://relay.example.com/private%23relay")
        )
        assertEquals(
            "wss://relay.example.com?token=a%26b",
            NostrRelayURL.normalized("wss://relay.example.com?token=a%26b")
        )
        assertEquals(
            "wss://relay.example.com/my%20relay",
            NostrRelayURL.normalized("wss://relay.example.com/my%20relay")
        )
        val escaped = NostrRelayURL.normalized("wss://relay.example.com/private%23relay?token=a%26b")
        assertEquals(escaped, NostrRelayURL.normalized(escaped!!))
    }
}
