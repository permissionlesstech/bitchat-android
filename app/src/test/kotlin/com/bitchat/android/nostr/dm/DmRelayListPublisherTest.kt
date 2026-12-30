package com.bitchat.android.nostr.dm

import android.content.Context
import android.os.Build
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class DmRelayListPublisherTest {

    @Test
    fun `publishes only on change and never in stealth mode or with empty relays`() {
        val alice = NostrIdentity.generate()
        val relays = listOf("wss://relay-one.example.org", "wss://relay-two.example.org")

        val first = DmRelayListPublisher.buildUpdate(
            identity = alice,
            relays = relays,
            allowPublish = true,
            lastDigest = null
        )
        assertNotNull(first)
        assertEquals(NostrKind.DM_RELAY_LIST, first!!.first.kind)
        assertEquals(relays, NostrProtocol.parseDmRelayList(first.first))

        // Same identity and relays: suppressed
        assertNull(
            DmRelayListPublisher.buildUpdate(
                identity = alice,
                relays = relays,
                allowPublish = true,
                lastDigest = first.second
            )
        )

        // Relay set changed: publishes again
        assertNotNull(
            DmRelayListPublisher.buildUpdate(
                identity = alice,
                relays = relays + "wss://relay-three.example.org",
                allowPublish = true,
                lastDigest = first.second
            )
        )

        // Stealth mode (allowPublish = false): suppressed
        assertNull(
            DmRelayListPublisher.buildUpdate(
                identity = alice,
                relays = relays,
                allowPublish = false,
                lastDigest = null
            )
        )

        // Empty relay list: suppressed
        assertNull(
            DmRelayListPublisher.buildUpdate(
                identity = alice,
                relays = emptyList(),
                allowPublish = true,
                lastDigest = null
            )
        )
    }

    @Test
    fun `stores digest only on NIP-01 OK, retries on failure, and resets on panic clear`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences(
            "dm-relay-list-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        val publisher = DmRelayListPublisher(prefs)
        val alice = NostrIdentity.generate()
        val bob = NostrIdentity.generate()
        val relays = listOf("wss://relay-one.example.org", "wss://relay-two.example.org")

        val sent = mutableListOf<NostrEvent>()
        val callbacks = mutableListOf<(Boolean) -> Unit>()
        var stillCurrent = true
        var allowPublish = true

        fun trigger(identity: NostrIdentity) {
            publisher.publishIfChanged(
                identity = identity,
                relays = relays,
                allowPublish = { allowPublish },
                send = { event, onAccepted ->
                    sent += event
                    callbacks += onAccepted
                },
                isStillCurrent = { stillCurrent }
            )
        }

        // In-flight deduplication: second call does not re-send while awaiting OK.
        trigger(alice)
        trigger(alice)
        assertEquals(1, sent.size)
        assertNull(prefs.getString(DmRelayListPublisher.DIGEST_KEY, null))

        // Relay rejected / timed out -> nothing stored, next call retries.
        callbacks[0](false)
        assertNull(prefs.getString(DmRelayListPublisher.DIGEST_KEY, null))
        trigger(alice)
        assertEquals(2, sent.size)

        // Relay accepted (NIP-01 OK) -> digest stored, subsequent call is a no-op.
        callbacks[1](true)
        val aliceDigest = prefs.getString(DmRelayListPublisher.DIGEST_KEY, null)
        assertNotNull(aliceDigest)
        trigger(alice)
        assertEquals(2, sent.size)

        // Identity changed mid-flight (e.g. panic wipe) -> stale OK does NOT overwrite digest.
        trigger(bob)
        assertEquals(3, sent.size)
        stillCurrent = false
        callbacks[2](true)
        assertEquals(aliceDigest, prefs.getString(DmRelayListPublisher.DIGEST_KEY, null))

        // Stealth mode suppresses publishing even after clear.
        publisher.clear()
        assertNull(prefs.getString(DmRelayListPublisher.DIGEST_KEY, null))
        stillCurrent = true
        allowPublish = false
        trigger(bob)
        assertEquals(3, sent.size)

        // Re-enabling publish sends after clear.
        allowPublish = true
        trigger(bob)
        assertEquals(4, sent.size)
        callbacks[3](true)
        assertNotNull(prefs.getString(DmRelayListPublisher.DIGEST_KEY, null))
    }
}
