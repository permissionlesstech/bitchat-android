package com.bitchat.android.nostr.dm

import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DmRelayListResolverTest {

    @Test
    fun `parses verified kind-10050, rejects forged or non-public URLs, and unsubscribes on match`() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val store = NostrPeerInteropStore()
        var nowMs = 1_000_000L

        val subscribed = mutableListOf<Triple<String, NostrFilter, (NostrEvent) -> Unit>>()
        val unsubscribed = mutableListOf<String>()

        val resolver = DmRelayListResolver(
            subscribe = { filter, id, _, handler ->
                subscribed += Triple(id, filter, handler)
            },
            unsubscribe = { id -> unsubscribed += id },
            peerInteropStore = store,
            scope = testScope,
            clockMs = { nowMs },
            lookupTimeoutMs = 4_000L,
            queryCooldownMs = 60_000L,
            relayTargetsProvider = { listOf("wss://default.example.org") }
        )

        val peer = NostrIdentity.generate()
        val attacker = NostrIdentity.generate()
        val resolvedCallbacks = mutableListOf<List<String>>()

        assertTrue(resolver.resolveIfStale(peer.publicKeyHex) { resolvedCallbacks += it })
        // Duplicate call while in flight is skipped.
        assertFalse(resolver.resolveIfStale(peer.publicKeyHex))
        assertEquals(1, subscribed.size)

        val (subId, filter, handler) = subscribed.single()
        assertEquals(listOf(NostrKind.DM_RELAY_LIST), filter.kinds)
        assertEquals(listOf(peer.publicKeyHex), filter.authors)

        // 1. Forged signature event is ignored; subscription remains active.
        val validBase = NostrProtocol.createDmRelayListEvent(
            listOf("wss://forged.example.org"),
            peer
        )
        handler(validBase.copy(sig = "0".repeat(128)))
        assertTrue(store.dmRelays(peer.publicKeyHex).isEmpty())
        assertTrue(unsubscribed.isEmpty())

        // 2. Event signed by a different author is ignored.
        handler(
            NostrProtocol.createDmRelayListEvent(
                listOf("wss://attacker.example.org"),
                attacker
            )
        )
        assertTrue(store.dmRelays(peer.publicKeyHex).isEmpty())
        assertTrue(unsubscribed.isEmpty())

        // 3. Event with only private/invalid URLs is ignored.
        val privateOnly = NostrEvent(
            pubkey = peer.publicKeyHex,
            createdAt = 100,
            kind = NostrKind.DM_RELAY_LIST,
            tags = listOf(
                listOf("relay", "ws://insecure.example.org"),
                listOf("relay", "wss://127.0.0.1"),
                listOf("relay", "wss://169.254.169.254"),
                listOf("relay", "wss://internal.local")
            ),
            content = ""
        ).sign(peer.privateKeyHex)
        handler(privateOnly)
        assertTrue(store.dmRelays(peer.publicKeyHex).isEmpty())
        assertTrue(unsubscribed.isEmpty())

        // 4. Valid signed kind-10050 with mixed valid + private URLs caches only validated public wss:// URLs.
        val validEvent = NostrEvent(
            pubkey = peer.publicKeyHex,
            createdAt = 200,
            kind = NostrKind.DM_RELAY_LIST,
            tags = listOf(
                listOf("relay", "WSS://Peer-One.Example.ORG:443/"),
                listOf("relay", "wss://10.0.0.1"),
                listOf("relay", "wss://peer-two.example.net/nostr/")
            ),
            content = ""
        ).sign(peer.privateKeyHex)
        handler(validEvent)

        val expected = listOf(
            "wss://peer-one.example.org",
            "wss://peer-two.example.net/nostr"
        )
        assertEquals(expected, store.dmRelays(peer.publicKeyHex))
        assertEquals(listOf(expected), resolvedCallbacks)
        assertEquals(listOf(subId), unsubscribed)

        // Cooldown prevents spamming relays immediately after resolution.
        assertFalse(resolver.resolveIfStale(peer.publicKeyHex))

        // After cooldown elapses, a fresh lookup is allowed.
        nowMs += 60_001L
        assertTrue(resolver.resolveIfStale(peer.publicKeyHex))
        assertEquals(2, subscribed.size)
        resolver.clear()
    }

    @Test
    fun `timeout unsubscribes and clear resets state for panic wipe`() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val store = NostrPeerInteropStore()
        val nowMs = 2_000_000L

        val subscribedIds = mutableListOf<String>()
        val unsubscribedIds = mutableListOf<String>()

        val resolver = DmRelayListResolver(
            subscribe = { _, id, _, _ -> subscribedIds += id },
            unsubscribe = { id -> unsubscribedIds += id },
            peerInteropStore = store,
            scope = testScope,
            clockMs = { nowMs },
            lookupTimeoutMs = 4_000L,
            queryCooldownMs = 60_000L,
            relayTargetsProvider = { listOf("wss://default.example.org") }
        )

        val peer = NostrIdentity.generate()
        assertTrue(resolver.resolveIfStale(peer.publicKeyHex))
        assertEquals(1, subscribedIds.size)
        assertTrue(unsubscribedIds.isEmpty())

        testScope.advanceTimeBy(4_000L)
        testScope.runCurrent()
        assertEquals(subscribedIds, unsubscribedIds)

        // Panic clear resets cooldown so the same pubkey can be queried immediately after wipe.
        resolver.clear()
        assertTrue(resolver.resolveIfStale(peer.publicKeyHex))
        assertEquals(2, subscribedIds.size)

        // Clearing while a lookup is active unsubscribes it immediately.
        resolver.clear()
        assertEquals(subscribedIds, unsubscribedIds)
    }

    @Test
    fun `callers joining an in-flight lookup are notified once, and never on timeout`() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val store = NostrPeerInteropStore()
        val handlers = mutableListOf<(NostrEvent) -> Unit>()

        val resolver = DmRelayListResolver(
            subscribe = { _, _, _, handler -> handlers += handler },
            unsubscribe = {},
            peerInteropStore = store,
            scope = testScope,
            clockMs = { 3_000_000L },
            lookupTimeoutMs = 4_000L,
            queryCooldownMs = 0L,
            relayTargetsProvider = { listOf("wss://default.example.org") }
        )
        val peer = NostrIdentity.generate()
        val first = mutableListOf<List<String>>()
        val joined = mutableListOf<List<String>>()

        assertTrue(resolver.resolveIfStale(peer.publicKeyHex) { first += it })
        // A second caller joins the running lookup instead of starting another one.
        assertFalse(resolver.resolveIfStale(peer.publicKeyHex) { joined += it })
        assertEquals(1, handlers.size)

        val relayList = NostrEvent(
            pubkey = peer.publicKeyHex,
            createdAt = 300,
            kind = NostrKind.DM_RELAY_LIST,
            tags = listOf(listOf("relay", "wss://inbox.example.org")),
            content = ""
        ).sign(peer.privateKeyHex)
        handlers.single()(relayList)
        // A late duplicate from another relay does not notify anyone again.
        handlers.single()(relayList)

        val expected = listOf(listOf("wss://inbox.example.org"))
        assertEquals(expected, first)
        assertEquals(expected, joined)

        // A lookup that times out without an answer leaves its waiter uncalled.
        val unanswered = mutableListOf<List<String>>()
        assertTrue(resolver.resolveIfStale(peer.publicKeyHex) { unanswered += it })
        testScope.advanceTimeBy(4_000L)
        testScope.runCurrent()
        assertTrue(unanswered.isEmpty())
        resolver.clear()
    }

    @Test
    fun `a repeat of the cached relay list keeps the lookup open for a newer one`() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val store = NostrPeerInteropStore()
        val handlers = mutableListOf<(NostrEvent) -> Unit>()
        val unsubscribed = mutableListOf<String>()

        val resolver = DmRelayListResolver(
            subscribe = { _, _, _, handler -> handlers += handler },
            unsubscribe = { id -> unsubscribed += id },
            peerInteropStore = store,
            scope = testScope,
            clockMs = { 4_000_000L },
            lookupTimeoutMs = 4_000L,
            queryCooldownMs = 0L,
            relayTargetsProvider = { listOf("wss://default.example.org", "wss://slow.example.org") }
        )
        val peer = NostrIdentity.generate()
        fun relayList(createdAt: Int, relay: String) = NostrEvent(
            pubkey = peer.publicKeyHex,
            createdAt = createdAt,
            kind = NostrKind.DM_RELAY_LIST,
            tags = listOf(listOf("relay", relay)),
            content = ""
        ).sign(peer.privateKeyHex)
        val oldList = relayList(400, "wss://old-inbox.example.org")
        val newList = relayList(500, "wss://new-inbox.example.org")

        // First lookup caches the old list.
        assertTrue(resolver.resolveIfStale(peer.publicKeyHex))
        handlers.last()(oldList)
        assertEquals(listOf("wss://old-inbox.example.org"), store.dmRelays(peer.publicKeyHex))
        assertEquals(1, unsubscribed.size)

        // On refresh a fast relay repeats the cached list before another relay has the new one.
        val resolved = mutableListOf<List<String>>()
        assertTrue(resolver.resolveIfStale(peer.publicKeyHex) { resolved += it })
        handlers.last()(oldList)
        assertEquals(1, unsubscribed.size)
        assertTrue(resolved.isEmpty())

        handlers.last()(newList)
        assertEquals(listOf("wss://new-inbox.example.org"), store.dmRelays(peer.publicKeyHex))
        assertEquals(listOf(listOf("wss://new-inbox.example.org")), resolved)
        assertEquals(2, unsubscribed.size)
        resolver.clear()
    }

    @Test
    fun `events follow only to inbox relays the earlier send missed`() {
        val testScope = TestScope(StandardTestDispatcher())
        val store = NostrPeerInteropStore()
        val handlers = mutableListOf<(NostrEvent) -> Unit>()
        val resolver = DmRelayListResolver(
            subscribe = { _, _, _, handler -> handlers += handler },
            unsubscribe = {},
            peerInteropStore = store,
            scope = testScope,
            clockMs = { 4_000_000L },
            queryCooldownMs = 0L,
            relayTargetsProvider = { listOf("wss://default.example.org") }
        )
        val peer = NostrIdentity.generate()
        val delivered = mutableListOf<List<String>>()

        resolver.deliverToMissedInboxRelays(
            peer.publicKeyHex,
            alreadySentTo = listOf("wss://cached-inbox.example.org")
        ) { delivered += it }
        val firstList = NostrProtocol.createDmRelayListEvent(
            listOf("wss://cached-inbox.example.org", "wss://member-inbox.example.org"),
            peer
        )
        handlers.single()(firstList)
        assertEquals(listOf(listOf("wss://member-inbox.example.org")), delivered)

        // Nothing follows when every advertised inbox already had the event.
        resolver.deliverToMissedInboxRelays(
            peer.publicKeyHex,
            alreadySentTo = listOf("wss://cached-inbox.example.org", "wss://member-inbox.example.org")
        ) { delivered += it }
        handlers.last()(
            NostrProtocol.createDmRelayListEvent(
                listOf("wss://member-inbox.example.org"),
                peer
            ).copy(createdAt = firstList.createdAt + 10).sign(peer.privateKeyHex)
        )
        assertEquals(1, delivered.size)
        resolver.clear()
    }

    @Test
    fun `lookups beyond the concurrency limit wait and still deliver`() {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        val store = NostrPeerInteropStore()
        val subscribed = mutableListOf<Pair<List<String>, (NostrEvent) -> Unit>>()
        val resolver = DmRelayListResolver(
            subscribe = { filter, _, _, handler -> subscribed += filter.authors.orEmpty() to handler },
            unsubscribe = {},
            peerInteropStore = store,
            scope = testScope,
            clockMs = { 4_000_000L },
            lookupTimeoutMs = 4_000L,
            queryCooldownMs = 60_000L,
            relayTargetsProvider = { listOf("wss://default.example.org") }
        )
        // A group send to ten members who each advertise their own inbox.
        val members = List(10) { NostrIdentity.generate() }
        val delivered = mutableMapOf<String, List<String>>()
        fun inboxOf(member: NostrIdentity) = "wss://inbox-${member.publicKeyHex.take(8)}.example.org"
        members.forEach { member ->
            resolver.deliverToMissedInboxRelays(member.publicKeyHex, alreadySentTo = emptyList()) {
                delivered[member.publicKeyHex] = it
            }
        }
        assertEquals(8, subscribed.size)
        // A second send to a waiting member joins its queued lookup.
        var joined: List<String>? = null
        resolver.deliverToMissedInboxRelays(members[9].publicKeyHex, alreadySentTo = emptyList()) {
            joined = it
        }

        fun answer(index: Int) {
            val member = members[index]
            subscribed.single { it.first == listOf(member.publicKeyHex) }.second(
                NostrProtocol.createDmRelayListEvent(listOf(inboxOf(member)), member)
            )
        }
        // An answered lookup hands its slot to the first waiting member.
        answer(0)
        assertEquals(9, subscribed.size)
        answer(8)
        assertEquals(10, subscribed.size)
        answer(9)
        // The unanswered ones time out and nothing else is waiting.
        testScope.advanceTimeBy(4_001)
        testScope.runCurrent()
        assertEquals(10, subscribed.size)

        listOf(0, 8, 9).forEach { index ->
            val member = members[index]
            assertEquals(listOf(inboxOf(member)), delivered[member.publicKeyHex])
        }
        assertEquals(listOf(inboxOf(members[9])), joined)
        resolver.clear()
    }
}
