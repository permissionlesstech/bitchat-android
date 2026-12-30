package com.bitchat.android.nostr.relay

import com.bitchat.android.nostr.protocol.NostrProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NostrDefaultRelaysTest {
    @Test
    fun `default relays match the iOS built-in relays`() {
        assertEquals(
            listOf(
                "wss://relay.primal.net",
                "wss://relay.ditto.pub",
                "wss://nostr.bitcoiner.social",
                "wss://nostr.data.haus"
            ),
            NostrRelayManager.defaultRelays()
        )
    }

    @Test
    fun `default relays exclude relays that lose or refuse private messages`() {
        val unusable = setOf(
            "wss://relay.damus.io", // accepts gift wraps, never returns them
            "wss://offchain.pub", // blocks Tor exits
            "wss://nostr21.com" // unreachable
        )

        assertTrue(NostrRelayManager.defaultRelays().none { it in unusable })
    }

    @Test
    fun `shared manager starts with every default relay`() {
        // The shared instance is built during companion initialization, so this also fails if the
        // default list is ever declared after it.
        val configured = NostrRelayManager.shared.getRelayStatuses().map { it.url }

        assertTrue(configured.containsAll(NostrRelayManager.defaultRelays()))
    }

    @Test
    fun `default relays are advertised unchanged in the DM relay list`() {
        val defaults = NostrRelayManager.defaultRelays()

        assertEquals(defaults, defaults.mapNotNull(NostrProtocol::normalizeRelayUrl).distinct())
    }
}
