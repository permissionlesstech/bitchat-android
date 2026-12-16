package com.bitchat.android.nostr

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.WebSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NostrRelayDefaultsTest {

    @Test
    fun `default DM relays match iOS builtInRelays and exclude nostr21`() {
        val defaults = NostrRelayManager.defaultRelays()
        assertEquals(
            listOf(
                "wss://relay.damus.io",
                "wss://nos.lol",
                "wss://relay.primal.net",
                "wss://offchain.pub"
            ),
            defaults
        )
        assertFalse(defaults.contains("wss://nostr21.com"))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val manager = NostrRelayManager(
                webSocketFactory = { WebSocket.Factory { _, _ -> error("unexpected socket open") } },
                scope = scope
            )
            assertEquals(defaults, manager.getRelayStatuses().map { it.url })
        } finally {
            scope.cancel()
        }
    }
}
