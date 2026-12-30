package com.bitchat.android.nostr.relay

import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.net.TorCircuitHealth
import com.bitchat.android.net.TorCircuits
import com.bitchat.android.nostr.protocol.NostrCrypto
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NostrRelayManagerPanicReconnectRobolectricTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val factory = FakeWebSocketFactory()
    private val fakeMonoMs = AtomicLong(1_000L)
    private val torReady = AtomicBoolean(true)
    private val manager = NostrRelayManager(
        webSocketFactory = { factory },
        scope = scope,
        monotonicClockMs = { fakeMonoMs.get() },
        awaitTorRoute = { torReady.get() }
    )

    @After
    fun tearDown() {
        LiveLocationPrivacyGate.update(false)
        scope.cancel()
    }

    @Test
    fun `panic wipe reconnects default relays on new sockets when connectivity was desired`() {
        val oldSockets = connectAndForgetInitialSockets()

        manager.clearAllOnPanic(reconnect = true)
        dispatcher.scheduler.runCurrent()

        assertEquals(
            NostrRelayManager.defaultRelays().toSet(),
            factory.openedSinceReset.map { it.url }.toSet()
        )
        assertTrue(oldSockets.all { it.closed })
    }

    @Test
    fun `inbox relays beyond the cap evict and release the least recently used one`() {
        connectAndForgetInitialSockets()
        val inboxes = (1..32).map { "wss://inbox-$it.example.org" }
        inboxes.forEach { manager.ensureDirectMessageRelays(listOf(it)) }
        dispatcher.scheduler.runCurrent()
        // Requesting the first inbox again makes the second one the least recently used.
        manager.ensureDirectMessageRelays(listOf(inboxes[0]))

        val newcomer = "wss://inbox-33.example.org"
        assertEquals(listOf(newcomer), manager.ensureDirectMessageRelays(listOf(newcomer)))
        dispatcher.scheduler.runCurrent()

        val urls = manager.getRelayStatuses().map { it.url }.toSet()
        assertTrue(newcomer in urls)
        assertTrue(inboxes[0] in urls)
        assertFalse(inboxes[1] in urls)
        assertTrue(factory.openedSinceReset.single { it.url == inboxes[1] }.closed)
        assertFalse(factory.openedSinceReset.single { it.url == inboxes[0] }.closed)
    }

    @Test
    fun `panic wipe does not reconnect relays that only the wiped session used`() {
        connectAndForgetInitialSockets()
        manager.connectToRelays(listOf(SESSION_RELAY))
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(SESSION_RELAY), factory.openedSinceReset.map { it.url })
        factory.reset()

        manager.clearAllOnPanic(reconnect = true)
        dispatcher.scheduler.runCurrent()

        assertFalse(factory.openedSinceReset.any { it.url == SESSION_RELAY })
        assertEquals(
            NostrRelayManager.defaultRelays().toSet(),
            manager.getRelayStatuses().map { it.url }.toSet()
        )
    }

    @Test
    fun `panic wipe resumes periodic subscription repair`() {
        connectAndForgetInitialSockets()
        manager.clearAllOnPanic(reconnect = true)
        dispatcher.scheduler.runCurrent()

        // The first delivery is refused, leaving the logical subscription unsent on the socket.
        factory.acceptSends = false
        manager.subscribe(
            filter = NostrFilter(kinds = listOf(NostrKind.TEXT_NOTE)),
            id = "post-panic",
            handler = {}
        )
        dispatcher.scheduler.runCurrent()
        assertFalse(anySocketSent("post-panic"))

        factory.acceptSends = true
        dispatcher.scheduler.advanceTimeBy(
            AppConstants.Nostr.SUBSCRIPTION_VALIDATION_INTERVAL_MS + 1
        )
        dispatcher.scheduler.runCurrent()

        assertTrue(anySocketSent("post-panic"))
    }

    @Test
    fun `panic wipe keeps relays offline when reconnect is withheld`() {
        connectAndForgetInitialSockets()

        manager.clearAllOnPanic(reconnect = false)
        dispatcher.scheduler.runCurrent()
        // A later relay request must not revive connectivity after a wipe that failed closed.
        manager.connectToRelays(listOf(SESSION_RELAY))
        dispatcher.scheduler.runCurrent()

        assertTrue(factory.openedSinceReset.isEmpty())
    }

    @Test
    fun `confirmed panic retry reconnects after earlier wipes withheld reconnect`() {
        connectAndForgetInitialSockets()
        manager.clearAllOnPanic(reconnect = false)
        manager.clearAllOnPanic(reconnect = false)
        dispatcher.scheduler.runCurrent()
        assertTrue(factory.openedSinceReset.isEmpty())

        manager.clearAllOnPanic(reconnect = true)
        dispatcher.scheduler.runCurrent()

        assertEquals(
            NostrRelayManager.defaultRelays().toSet(),
            factory.openedSinceReset.map { it.url }.toSet()
        )
    }

    @Test
    fun `flapping relay that opens and closes immediately escalates reconnect backoff`() {
        manager.connect()
        dispatcher.scheduler.runCurrent()

        val firstRelayUrl = NostrRelayManager.defaultRelays().first()
        val fakeResponse = okhttp3.Response.Builder()
            .request(Request.Builder().url(firstRelayUrl.replace("wss://", "https://")).build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()

        // Simulate 4 rapid open->close flaps (never stable >= 30s)
        repeat(4) { expectedAttempt ->
            val socketAndListener = factory.openedWithListeners.last { it.first.url == firstRelayUrl }
            socketAndListener.second.onOpen(socketAndListener.first, fakeResponse)
            socketAndListener.second.onClosed(socketAndListener.first, 1000, "immediate close")
            val relay = manager.getRelayStatuses().first { it.url == firstRelayUrl }
            assertEquals(expectedAttempt + 1, relay.reconnectAttempts)
            val delayMs = RelayReconnectPolicy.backoffMs(expectedAttempt + 1)
            dispatcher.scheduler.advanceTimeBy(delayMs + 1)
            dispatcher.scheduler.runCurrent()
        }

        // Subsequent connection failures (never opening again) must continue escalating even past 30s.
        fakeMonoMs.addAndGet(60_000L)
        val socketAndListener = factory.openedWithListeners.last { it.first.url == firstRelayUrl }
        socketAndListener.second.onFailure(socketAndListener.first, RuntimeException("connect failed"), null)
        val relayAfterFail = manager.getRelayStatuses().first { it.url == firstRelayUrl }
        assertEquals(5, relayAfterFail.reconnectAttempts)
    }

    @Test
    fun `monotonic stability threshold escalates below 30s and resets at 30s`() {
        manager.connect()
        dispatcher.scheduler.runCurrent()

        val firstRelayUrl = NostrRelayManager.defaultRelays().first()
        val fakeResponse = okhttp3.Response.Builder()
            .request(Request.Builder().url(firstRelayUrl.replace("wss://", "https://")).build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()

        // First disconnect establishes attempt = 1
        var pair = factory.openedWithListeners.last { it.first.url == firstRelayUrl }
        pair.second.onOpen(pair.first, fakeResponse)
        fakeMonoMs.addAndGet(1_000L)
        pair.second.onClosed(pair.first, 1000, "flap 1")
        assertEquals(1, manager.getRelayStatuses().first { it.url == firstRelayUrl }.reconnectAttempts)
        dispatcher.scheduler.advanceTimeBy(RelayReconnectPolicy.backoffMs(1) + 1)
        dispatcher.scheduler.runCurrent()

        // 29,999ms open -> still below stability threshold -> escalates to attempt 2
        pair = factory.openedWithListeners.last { it.first.url == firstRelayUrl }
        pair.second.onOpen(pair.first, fakeResponse)
        fakeMonoMs.addAndGet(29_999L)
        pair.second.onClosed(pair.first, 1000, "below threshold")
        assertEquals(2, manager.getRelayStatuses().first { it.url == firstRelayUrl }.reconnectAttempts)
        dispatcher.scheduler.advanceTimeBy(RelayReconnectPolicy.backoffMs(2) + 1)
        dispatcher.scheduler.runCurrent()

        // Exactly 30,000ms open -> stable -> resets previous attempts to 0, so next attempt is 1
        pair = factory.openedWithListeners.last { it.first.url == firstRelayUrl }
        pair.second.onOpen(pair.first, fakeResponse)
        fakeMonoMs.addAndGet(30_000L)
        pair.second.onClosed(pair.first, 1000, "stable then closed")
        assertEquals(1, manager.getRelayStatuses().first { it.url == firstRelayUrl }.reconnectAttempts)
    }

    @Test
    fun `network recovery does not reopen a revoked live-location relay`() {
        connectAndForgetInitialSockets()
        LiveLocationPrivacyGate.update(true)
        val liveToken = LiveLocationPrivacyGate.captureToken()!!

        // Inject a synthetic live-location-only relay into relaysList + liveLocationRelayTokens
        val liveOnlyUrl = "wss://live-only-geo.example"
        val liveTokensField = RelayLeaseRegistry::class.java.getDeclaredField("liveLocationRelayTokens")
            .apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (liveTokensField.get(manager.relaySession().leases) as MutableMap<String, Long>)[liveOnlyUrl] = liveToken

        val relaysField = RelaySession::class.java.getDeclaredField("relaysList")
            .apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val relaysList = relaysField.get(manager.relaySession()) as MutableList<NostrRelayManager.Relay>
        synchronized(relaysList) {
            relaysList.add(NostrRelayManager.Relay(liveOnlyUrl))
        }

        // Revoke live location -> removes liveOnlyUrl and clears liveLocationRelayTokens
        LiveLocationPrivacyGate.update(false)
        // Even if a stale entry remained in a reconnect snapshot, missing token must fail closed
        synchronized(relaysList) {
            relaysList.add(NostrRelayManager.Relay(liveOnlyUrl))
        }
        factory.reset()

        manager.reconnectDisconnectedRelays(resetBackoff = true)
        dispatcher.scheduler.runCurrent()

        assertFalse(
            "revoked live-location relay must never be reopened on network recovery",
            factory.openedSinceReset.any { it.url == liveOnlyUrl }
        )
    }

    @Test
    fun `slow Tor route timeout schedules backoff retry and recovers once Tor is ready`() {
        val routeChecks = AtomicInteger(0)
        val slowTorManager = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { fakeMonoMs.get() },
            awaitTorRoute = {
                // Fail first wave (4 default relays), then succeed once Tor recovers
                routeChecks.incrementAndGet() > NostrRelayManager.defaultRelays().size
            }
        )

        slowTorManager.connect()
        dispatcher.scheduler.runCurrent()
        assertTrue("no sockets should open while Tor route timed out", factory.openedSinceReset.isEmpty())

        // Backoff retry should fire and connect all default relays once Tor route is ready
        dispatcher.scheduler.advanceTimeBy(RelayReconnectPolicy.backoffMs(1) + 1)
        dispatcher.scheduler.runCurrent()

        assertEquals(
            NostrRelayManager.defaultRelays().toSet(),
            factory.openedSinceReset.map { it.url }.toSet()
        )
    }

    @Test
    fun `relays reconnect at once when Tor recovers from an outage`() {
        val circuits = MutableStateFlow(TorCircuits())
        NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { fakeMonoMs.get() },
            awaitTorRoute = { true },
            torCircuits = circuits
        ).connect()
        dispatcher.scheduler.runCurrent()

        circuits.value = TorCircuits(TorCircuitHealth.FAILING)
        val relayUrl = NostrRelayManager.defaultRelays().first()
        val (socket, listener) = factory.openedWithListeners.last { it.first.url == relayUrl }
        listener.onFailure(socket, IOException("scripted connect failure"), null)
        dispatcher.scheduler.runCurrent()
        val opened = factory.openedWithListeners.size

        // No virtual time passes, so only the recovery can have triggered the new attempt.
        circuits.value = TorCircuits(TorCircuitHealth.WORKING)
        dispatcher.scheduler.runCurrent()

        assertEquals(opened + 1, factory.openedWithListeners.size)
        assertEquals(relayUrl, factory.openedWithListeners.last().first.url)
    }

    @Test
    fun `a doubt about Tor is put to different relays without waiting for their backoff`() {
        val circuits = connectWithLongBackoffs()

        circuits.value = TorCircuits(TorCircuitHealth.IN_DOUBT)
        val opened = failEveryAttemptFor(ONE_MINUTE_MS)

        assertEquals(TorProbePolicy.MAX_PROBES_IN_DOUBT, opened.size)
        assertEquals("each relay is asked once first", opened.size, opened.toSet().size)
    }

    @Test
    fun `an outage of Tor is probed until it ends`() {
        val circuits = connectWithLongBackoffs()

        circuits.value = TorCircuits(TorCircuitHealth.FAILING)
        assertEquals(4, failEveryAttemptFor(ONE_MINUTE_MS).size)

        circuits.value = TorCircuits(TorCircuitHealth.WORKING)
        dispatcher.scheduler.runCurrent()
        factory.reset()
        dispatcher.scheduler.advanceTimeBy(ONE_MINUTE_MS)
        assertTrue("open sockets need no probes", factory.openedSinceReset.isEmpty())
    }

    @Test
    fun `every new doubt about Tor is looked into`() {
        val circuits = connectWithLongBackoffs()

        circuits.value = TorCircuits(TorCircuitHealth.IN_DOUBT, failureRun = 1)
        failEveryAttemptFor(ONE_MINUTE_MS)
        assertTrue("one doubt has a limit", failEveryAttemptFor(ONE_MINUTE_MS).isEmpty())

        circuits.value = TorCircuits(TorCircuitHealth.IN_DOUBT, failureRun = 2)
        assertFalse(failEveryAttemptFor(ONE_MINUTE_MS).isEmpty())
    }

    @Test
    fun `an outage can end while every relay is connected`() {
        val circuits = MutableStateFlow(TorCircuits())
        val tried = mutableListOf<String>()
        val probing = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { fakeMonoMs.get() },
            awaitTorRoute = { true },
            torCircuits = circuits,
            tryTorCircuit = { host, port -> tried += "wss://$host".also { assertEquals(443, port) } }
        )
        probing.connect()
        dispatcher.scheduler.runCurrent()
        circuits.value = TorCircuits(TorCircuitHealth.FAILING)
        dispatcher.scheduler.advanceTimeBy(ONE_MINUTE_MS)
        dispatcher.scheduler.runCurrent()
        assertTrue("connecting relays will have an answer soon", tried.isEmpty())

        factory.openedWithListeners.toList().forEach { (socket, listener) ->
            listener.onOpen(socket, switchingProtocols(socket.request()))
        }
        factory.reset()
        dispatcher.scheduler.advanceTimeBy(ONE_MINUTE_MS)
        dispatcher.scheduler.runCurrent()

        assertEquals(NostrRelayManager.defaultRelays().toSet(), tried.toSet())
        assertTrue("open sockets are left alone", factory.openedSinceReset.isEmpty())
    }

    @Test
    fun `losing location access stops trying a connected live-location relay`() {
        LiveLocationPrivacyGate.update(true)
        val circuits = MutableStateFlow(TorCircuits())
        val running = mutableSetOf<String>()
        val liveHost = "live-only-geo.example"
        val probing = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { fakeMonoMs.get() },
            awaitTorRoute = { true },
            torCircuits = circuits,
            tryTorCircuit = { host, _ ->
                running += host
                try {
                    awaitCancellation()
                } finally {
                    running -= host
                }
            },
            closestRelaysForGeohash = { _, _ -> listOf("wss://$liveHost") }
        )
        probing.connect()
        probing.ensureGeohashRelaysConnected(
            geohash = "s0000",
            liveLocationToken = LiveLocationPrivacyGate.captureToken()!!
        )
        dispatcher.scheduler.runCurrent()
        factory.openedWithListeners.toList().forEach { (socket, listener) ->
            listener.onOpen(socket, switchingProtocols(socket.request()))
        }

        circuits.value = TorCircuits(TorCircuitHealth.FAILING)
        dispatcher.scheduler.advanceTimeBy(5 * ONE_MINUTE_MS)
        dispatcher.scheduler.runCurrent()
        assertTrue("the live-location relay is being tried", liveHost in running)

        LiveLocationPrivacyGate.update(false)
        dispatcher.scheduler.runCurrent()

        assertTrue("no attempt outlives the access", liveHost !in running)
        assertTrue("other relays are still being tried", running.isNotEmpty())

        probing.clearAllOnPanic(reconnect = false)
        dispatcher.scheduler.runCurrent()
        assertTrue("no attempt outlives a panic wipe", running.isEmpty())
    }

    private fun switchingProtocols(request: Request) = okhttp3.Response.Builder()
        .request(request)
        .protocol(okhttp3.Protocol.HTTP_1_1)
        .code(101)
        .message("Switching Protocols")
        .build()

    /** Connects and fails every relay until its next regular attempt is minutes away. */
    private fun connectWithLongBackoffs(): MutableStateFlow<TorCircuits> {
        val circuits = MutableStateFlow(TorCircuits())
        val probing = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { fakeMonoMs.get() },
            awaitTorRoute = { true },
            torCircuits = circuits
        )
        probing.connect()
        dispatcher.scheduler.runCurrent()
        for (attempt in 1..RelayReconnectPolicy.SATURATION_ATTEMPTS) {
            failOpenSockets()
            if (attempt == RelayReconnectPolicy.SATURATION_ATTEMPTS) break
            dispatcher.scheduler.advanceTimeBy(RelayReconnectPolicy.backoffMs(attempt) + 1)
            dispatcher.scheduler.runCurrent()
        }
        return circuits
    }

    private fun failOpenSockets() {
        val open = factory.openedWithListeners.toList()
        factory.openedWithListeners.clear()
        open.forEach { (socket, listener) ->
            listener.onFailure(socket, IOException("scripted connect failure"), null)
        }
        dispatcher.scheduler.runCurrent()
    }

    /** Returns the relays that were tried, in order. */
    private fun failEveryAttemptFor(durationMs: Long): List<String> {
        val tried = mutableListOf<String>()
        repeat((durationMs / 1_000L).toInt()) {
            dispatcher.scheduler.advanceTimeBy(1_000L)
            dispatcher.scheduler.runCurrent()
            tried += factory.openedWithListeners.map { it.first.url }
            failOpenSockets()
        }
        return tried
    }

    @Test
    fun `background dead-relay throttle does not defer a subscription sole target and foregrounding recovers throttled relays`() {
        val isBackground = MutableStateFlow(true)
        val bgManager = NostrRelayManager(
            webSocketFactory = { factory },
            scope = scope,
            monotonicClockMs = { fakeMonoMs.get() },
            awaitTorRoute = { true },
            backgroundStateFlow = isBackground
        )
        bgManager.connect()
        dispatcher.scheduler.runCurrent()

        val defaultRelays = NostrRelayManager.defaultRelays()
        val healthyUrl = defaultRelays[0]
        val deadDefaultUrl = defaultRelays[1]
        val soleTargetUrl = "wss://sole-target.example"

        // Mark one default relay healthy so _isConnected == true
        val okResponse = okhttp3.Response.Builder()
            .request(Request.Builder().url(healthyUrl.replace("wss://", "https://")).build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()
        val healthyPair = factory.openedWithListeners.last { it.first.url == healthyUrl }
        val relaysBeforeOpen = bgManager.relays.value
        healthyPair.second.onOpen(healthyPair.first, okResponse)
        // Verify immutable snapshot emission (R2-SD5): new status list differs from previous snapshot
        assertFalse(relaysBeforeOpen.first { it.url == healthyUrl }.isConnected)
        assertTrue(bgManager.relays.value.first { it.url == healthyUrl }.isConnected)

        // Connect soleTargetUrl and subscribe exclusively to it
        bgManager.connectToRelays(listOf(soleTargetUrl))
        dispatcher.scheduler.runCurrent()
        bgManager.subscribe(
            filter = NostrFilter(kinds = listOf(NostrKind.TEXT_NOTE)),
            id = "sole-sub",
            handler = {},
            targetRelayUrls = listOf(soleTargetUrl)
        )

        // Fail both soleTargetUrl and deadDefaultUrl 4 times while backgrounded
        repeat(4) { attempt ->
            val solePair = factory.openedWithListeners.last { it.first.url == soleTargetUrl }
            solePair.second.onFailure(solePair.first, RuntimeException("fail"), null)
            val deadPair = factory.openedWithListeners.last { it.first.url == deadDefaultUrl }
            deadPair.second.onFailure(deadPair.first, RuntimeException("fail"), null)

            if (attempt < 3) {
                dispatcher.scheduler.advanceTimeBy(RelayReconnectPolicy.backoffMs(attempt + 1) + 1)
                dispatcher.scheduler.runCurrent()
            }
        }

        // At attempt 4: soleTargetUrl MUST NOT be throttled to 15m (normal backoff is 8s),
        // whereas deadDefaultUrl (which has healthyUrl serving general subscriptions) IS throttled to 15m!
        factory.reset()
        dispatcher.scheduler.advanceTimeBy(RelayReconnectPolicy.backoffMs(4) + 1)
        dispatcher.scheduler.runCurrent()
        assertTrue(
            "sole subscription target must reconnect on normal backoff even in background",
            factory.openedSinceReset.any { it.url == soleTargetUrl }
        )
        assertFalse(
            "unrelated dead default relay should remain throttled in background",
            factory.openedSinceReset.any { it.url == deadDefaultUrl }
        )

        // Returning to foreground immediately recovers the background-throttled relay
        factory.reset()
        isBackground.value = false
        dispatcher.scheduler.runCurrent()
        assertTrue(
            "foregrounding must immediately reconnect background-throttled relays",
            factory.openedSinceReset.any { it.url == deadDefaultUrl }
        )
    }

    @Test
    fun `panic wipe leaves a manager that was never connected offline`() {
        manager.clearAllOnPanic(reconnect = true)
        dispatcher.scheduler.runCurrent()

        assertTrue(factory.openedSinceReset.isEmpty())
    }

    @Test
    fun `confirmed publish reports the relay's answer, a lost relay and silence`() {
        val (privateKey, publicKey) = NostrCrypto.generateKeyPair()
        fun event(content: String) = NostrEvent(
            pubkey = publicKey,
            createdAt = 1_700_000_000,
            kind = NostrKind.GIFT_WRAP,
            tags = emptyList(),
            content = content
        ).sign(privateKey)
        val results = mutableListOf<Boolean>()
        fun publish(event: NostrEvent) = manager.sendEventConfirmed(event) { results += it }

        publish(event("offline"))
        assertEquals(listOf(false), results)
        assertFalse(manager.isDirectMessageRelayConnected)

        manager.connect()
        dispatcher.scheduler.runCurrent()
        val (socket, listener) = factory.openedWithListeners.first()
        listener.onOpen(
            socket,
            okhttp3.Response.Builder()
                .request(socket.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
        )
        assertTrue(manager.isDirectMessageRelayConnected)

        results.clear()
        val accepted = event("accepted")
        publish(accepted)
        dispatcher.scheduler.runCurrent()
        assertTrue(socket.sent.any { accepted.id in it })
        assertTrue(results.isEmpty())
        listener.onMessage(socket, """["OK","${accepted.id}",true,""]""")
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(true), results)

        publish(event("silence"))
        dispatcher.scheduler.advanceTimeBy(10_001)
        assertEquals(listOf(true, false), results)

        publish(event("lost"))
        dispatcher.scheduler.runCurrent()
        listener.onClosed(socket, 1000, "gone")
        assertEquals(listOf(true, false, false), results)
    }

    @Test
    fun `confirmed publish queues the event for an inbox relay that is still connecting`() {
        val (privateKey, publicKey) = NostrCrypto.generateKeyPair()
        val event = NostrEvent(
            pubkey = publicKey,
            createdAt = 1_700_000_000,
            kind = NostrKind.GIFT_WRAP,
            tags = emptyList(),
            content = "group delivery"
        ).sign(privateKey)
        val results = mutableListOf<Boolean>()
        manager.connect()
        dispatcher.scheduler.runCurrent()
        val (defaultSocket, defaultListener) = factory.openedWithListeners.first()
        defaultListener.onOpen(defaultSocket, switchingProtocols(defaultSocket))

        val inbox = "wss://member-inbox.example.org"
        manager.sendEventConfirmed(event, extraRelayUrls = listOf(inbox)) { results += it }
        dispatcher.scheduler.runCurrent()
        defaultListener.onMessage(defaultSocket, """["OK","${event.id}",true,""]""")
        dispatcher.scheduler.runCurrent()
        // The default relay's answer completes the send before the inbox has connected.
        assertEquals(listOf(true), results)
        val (inboxSocket, inboxListener) = factory.openedWithListeners.single { it.first.url == inbox }
        assertFalse(inboxSocket.sent.any { event.id in it })

        inboxListener.onOpen(inboxSocket, switchingProtocols(inboxSocket))
        dispatcher.scheduler.runCurrent()

        assertTrue(inboxSocket.sent.any { event.id in it })
    }

    @Test
    fun `inbox relays still owed queued events are not evicted by a large send`() {
        connectAndForgetInitialSockets()
        val (privateKey, publicKey) = NostrCrypto.generateKeyPair()
        // One member inbox each, more than the usual cap of 32, all still connecting.
        val inboxes = (1..40).map { "wss://member-$it.example.org" }
        val events = inboxes.map { inbox ->
            NostrEvent(
                pubkey = publicKey,
                createdAt = 1_700_000_000,
                kind = NostrKind.GIFT_WRAP,
                tags = emptyList(),
                content = inbox
            ).sign(privateKey).also { manager.sendEventToInboxRelays(it, listOf(inbox)) }
        }
        dispatcher.scheduler.runCurrent()

        assertTrue(factory.openedSinceReset.none { it.closed })
        assertTrue(inboxes.all { inbox -> manager.getRelayStatuses().any { it.url == inbox } })

        // Each one still gets its event once it connects.
        inboxes.zip(events).forEach { (inbox, event) ->
            val (socket, listener) = factory.openedWithListeners.single { it.first.url == inbox }
            listener.onOpen(socket, switchingProtocols(socket))
            dispatcher.scheduler.runCurrent()
            assertTrue(socket.sent.any { event.id in it })
        }

        // Once drained, the next request trims the held inbox relays back to the cap.
        manager.ensureDirectMessageRelays(listOf("wss://member-41.example.org"))
        dispatcher.scheduler.runCurrent()
        val heldInboxes = manager.getRelayStatuses().count { it.url.startsWith("wss://member-") }
        assertEquals(32, heldInboxes)
    }

    private fun switchingProtocols(socket: WebSocket): okhttp3.Response =
        okhttp3.Response.Builder()
            .request(socket.request())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()

    private fun connectAndForgetInitialSockets(): List<FakeWebSocket> {
        manager.connect()
        dispatcher.scheduler.runCurrent()
        val initialSockets = factory.openedSinceReset.toList()
        assertEquals(NostrRelayManager.defaultRelays().size, initialSockets.size)
        factory.reset()
        return initialSockets
    }

    private fun anySocketSent(subscriptionId: String): Boolean =
        factory.openedSinceReset.any { socket ->
            socket.sent.any { it.contains("\"$subscriptionId\"") }
        }

    private class FakeWebSocketFactory : WebSocket.Factory {
        val openedSinceReset = mutableListOf<FakeWebSocket>()
        val openedWithListeners = mutableListOf<Pair<FakeWebSocket, WebSocketListener>>()

        @Volatile
        var acceptSends = true

        fun reset() {
            openedSinceReset.clear()
            openedWithListeners.clear()
        }

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
            FakeWebSocket(request, this).also { ws ->
                openedSinceReset.add(ws)
                openedWithListeners.add(ws to listener)
            }
    }

    private class FakeWebSocket(
        private val originalRequest: Request,
        private val factory: FakeWebSocketFactory
    ) : WebSocket {
        val url: String = RELAY_URL_PATTERN.replace(originalRequest.url.toString(), "wss://")
            .trimEnd('/')
        val sent = mutableListOf<String>()
        var closed = false

        override fun request(): Request = originalRequest
        override fun queueSize(): Long = 0
        override fun send(text: String): Boolean {
            if (!factory.acceptSends) return false
            sent += text
            return true
        }
        override fun send(bytes: ByteString): Boolean = factory.acceptSends
        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }
        override fun cancel() {
            closed = true
        }
    }

    private companion object {
        const val SESSION_RELAY = "wss://session-relay.example"
        const val ONE_MINUTE_MS = 60_000L

        // OkHttp canonicalizes ws/wss request URLs to http/https.
        val RELAY_URL_PATTERN = Regex("^https://")
    }
}
