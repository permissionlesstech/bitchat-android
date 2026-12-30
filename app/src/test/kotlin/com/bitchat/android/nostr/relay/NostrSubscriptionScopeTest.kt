package com.bitchat.android.nostr.relay

import android.app.Application
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.NostrBackgroundRuntime
import com.bitchat.android.nostr.dm.NostrTransport
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.nostr.protocol.NostrKind
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], application = Application::class)
class NostrSubscriptionScopeTest {

    private lateinit var app: Application
    private var previousNetworkAvailable: Boolean = true
    private var previousPanicReconnectWithheld: Boolean = false

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        NostrRelayManager.getInstance(app)
        previousNetworkAvailable = networkAvailableFlag().getAndSet(false)
        previousPanicReconnectWithheld = panicReconnectWithheldFlag().get()
        NostrBackgroundRuntime.stopForPanic()
        NostrRelayManager.shared.clearAllOnPanic(reconnect = false)
        NostrRelayManager.shared.disconnect()
        clearIdentityCaches()
        GeohashAliasRegistry.clear()
        GeohashConversationRegistry.clear()
    }

    @After
    fun tearDown() {
        NostrBackgroundRuntime.stopForPanic()
        NostrRelayManager.shared.clearAllOnPanic(reconnect = false)
        NostrRelayManager.shared.disconnect()
        networkAvailableFlag().set(previousNetworkAvailable)
        panicReconnectWithheldFlag().set(previousPanicReconnectWithheld)
        LocationChannelManager.getInstance(app).select(ChannelID.Mesh)
        clearIdentityCaches()
        GeohashAliasRegistry.clear()
        GeohashConversationRegistry.clear()
    }

    private fun networkAvailableFlag(): AtomicBoolean =
        ReflectionHelpers.getField<RelaySessionState>(NostrRelayManager.shared.relaySession(), "state")
            .networkAvailable

    private fun panicReconnectWithheldFlag(): AtomicBoolean =
        ReflectionHelpers.getField(NostrRelayManager.shared.relaySession(), "panicReconnectWithheld")

    private fun clearIdentityCaches() {
        ReflectionHelpers.setField(NostrIdentityBridge, "cachedCurrentIdentity", null)
        val geoCache = ReflectionHelpers.getField<ConcurrentHashMap<String, NostrIdentity>>(
            NostrIdentityBridge,
            "geohashIdentityCache"
        )
        geoCache.clear()
    }

    private fun seedIdentities(vararg geohashes: String) {
        ReflectionHelpers.setField(NostrIdentityBridge, "cachedCurrentIdentity", NostrIdentity.generate())
        val geoCache = ReflectionHelpers.getField<ConcurrentHashMap<String, NostrIdentity>>(
            NostrIdentityBridge,
            "geohashIdentityCache"
        )
        geohashes.forEach { geoCache[it] = NostrIdentity.generate() }
    }

    @Test
    fun `subscribeGiftWraps scopes subscriptions strictly to default relays`() {
        val identity = NostrIdentity.generate()
        val manager = NostrSubscriptionManager(app, owner = NostrRelayManager.OWNER_BACKGROUND)

        manager.subscribeGiftWraps(
            pubkey = identity.publicKeyHex,
            sinceMs = 1_700_000_000_000L,
            id = "chat-messages",
            handler = {}
        )

        val sub = NostrRelayManager.shared.getActiveSubscriptions()["chat-messages"]
        assertNotNull(sub)
        assertEquals(NostrRelayManager.defaultRelays().toSet(), sub!!.targetRelayUrls)
    }

    @Test
    fun `background runtime uses opaque subscription IDs, scopes gift wraps, and unsubscribes on switch`() {
        seedIdentities("9q8yyk8y", "u4pruydq", "ezs42e44")

        NostrBackgroundRuntime.initialize(app)
        NostrBackgroundRuntime.ensureConversationDm("9q8yyk8y")
        LocationChannelManager.getInstance(app).select(
            ChannelID.Location(GeohashChannel(GeohashChannelLevel.BUILDING, "u4pruydq"))
        )

        waitUntil {
            val subs = NostrRelayManager.shared.getActiveSubscriptions()
            subs.values.count { it.filter.kinds == listOf(NostrKind.GIFT_WRAP) } == 3 &&
                subs.values.any { it.filter.kinds == listOf(NostrKind.EPHEMERAL_EVENT) }
        }

        val initialSubs = NostrRelayManager.shared.getActiveSubscriptions()
        initialSubs.keys.forEach { id ->
            assertFalse("Subscription ID leaked conversation geohash: $id", id.contains("9q8yyk8y"))
            assertFalse("Subscription ID leaked selected geohash: $id", id.contains("u4pruydq"))
        }

        val giftWrapSubs = initialSubs.values.filter { it.filter.kinds == listOf(NostrKind.GIFT_WRAP) }
        assertEquals(3, giftWrapSubs.size)
        // Location-channel DMs also use a relay that v2.2.0 knows; the account inbox does not.
        val (geohashDmSubs, accountSubs) = giftWrapSubs.partition { it.id.startsWith("geo-dm-") }
        assertEquals(2, geohashDmSubs.size)
        geohashDmSubs.forEach { assertEquals(NostrRelayManager.geohashDmRelays().toSet(), it.targetRelayUrls) }
        assertEquals(NostrRelayManager.defaultRelays().toSet(), accountSubs.single().targetRelayUrls)

        val firstChannelSubIds = initialSubs.keys.filter { it.startsWith("geohash-") || (it.startsWith("geo-dm-") && !it.startsWith("geo-dm-conversation-")) }.toSet()
        assertEquals(2, firstChannelSubIds.size)

        // Switching channels must close the previous opaque subscriptions and open fresh ones.
        LocationChannelManager.getInstance(app).select(
            ChannelID.Location(GeohashChannel(GeohashChannelLevel.BUILDING, "ezs42e44"))
        )
        waitUntil {
            val subs = NostrRelayManager.shared.getActiveSubscriptions()
            firstChannelSubIds.none { it in subs } &&
                subs.values.count { it.filter.kinds == listOf(NostrKind.GIFT_WRAP) } == 3 &&
                subs.values.any { it.filter.kinds == listOf(NostrKind.EPHEMERAL_EVENT) }
        }

        val switchedSubs = NostrRelayManager.shared.getActiveSubscriptions()
        switchedSubs.keys.forEach { id ->
            assertFalse("Subscription ID leaked switched geohash: $id", id.contains("ezs42e44"))
        }
    }

    @Test
    fun `a panic wipe gives the same geohash new subscription IDs`() {
        val geohash = "9q8yyk8y"
        fun conversationSubId(): String {
            seedIdentities(geohash)
            NostrBackgroundRuntime.initialize(app)
            NostrBackgroundRuntime.ensureConversationDm(geohash)
            fun ids() = NostrRelayManager.shared.getActiveSubscriptions().keys
                .filter { it.startsWith("geo-dm-conversation-") }
            waitUntil { ids().size == 1 }
            return ids().single()
        }

        val before = conversationSubId()
        NostrBackgroundRuntime.stopForPanic()
        NostrRelayManager.shared.clearAllOnPanic(reconnect = false)

        assertNotEquals(before, conversationSubId())
    }

    @Test
    fun `the relay kept for v2_2_0 is released when no location chat needs it`() {
        seedIdentities("u4pruydq")
        val legacy = (NostrRelayManager.geohashDmRelays() - NostrRelayManager.defaultRelays().toSet()).single()
        fun isHeld() = NostrRelayManager.shared.getRelayStatuses().any { it.url == legacy }

        NostrBackgroundRuntime.initialize(app)
        LocationChannelManager.getInstance(app).select(
            ChannelID.Location(GeohashChannel(GeohashChannelLevel.BUILDING, "u4pruydq"))
        )
        waitUntil { isHeld() }
        LocationChannelManager.getInstance(app).select(ChannelID.Mesh)
        waitUntil { !isHeld() }
    }

    @Test
    fun `geohash DM sends target default relays instead of queuing on extra inbox relays`() {
        val extraRelay = "wss://stranger-inbox-0.example.org"
        NostrRelayManager.shared.ensureDirectMessageRelays(listOf(extraRelay))
        assertTrue(NostrRelayManager.shared.getRelayStatuses().any { it.url == extraRelay })

        val sender = NostrIdentity.generate()
        val recipient = NostrIdentity.generate()
        val transport = NostrTransport(
            context = app,
            dispatcher = Dispatchers.Unconfined
        )
        transport.sendDeliveryAckGeohash("geo-ack-1", recipient.publicKeyHex, sender)

        // Requesting 32 distinct inbox relays evicts extraRelay iff nothing is queued for it.
        NostrRelayManager.shared.ensureDirectMessageRelays(
            (1..32).map { "wss://fill-$it.example.org" }
        )
        assertFalse(
            "Geohash DM queued onto an unrelated kind:10050 extra relay",
            NostrRelayManager.shared.getRelayStatuses().any { it.url == extraRelay }
        )
    }

    private fun waitUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", condition())
    }
}
