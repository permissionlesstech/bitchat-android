package com.bitchat.android.nostr

import android.app.Application
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.google.gson.JsonParser
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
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
import org.robolectric.annotation.Config

/** Publishing to simulated relays that take only so many events a minute, and ban whoever goes on. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NostrRelayRateLimitRobolectricTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val nowMs get() = dispatcher.scheduler.currentTime
    private val relays = mutableMapOf<String, StrictRelay>()
    /** Events a minute, by relay. The others take everything. */
    private val limits = mutableMapOf<String, Int>()
    private val identity = NostrIdentity.fromPrivateKey("99".repeat(32))
    private val strictUrl = NostrRelayManager.defaultRelays()[0]
    private val easyUrl = NostrRelayManager.defaultRelays()[1]

    private val manager = newManager(scope)

    private fun newManager(scope: CoroutineScope) = NostrRelayManager(
        webSocketFactory = {
            WebSocket.Factory { request, listener ->
                val url = "wss://" + request.url.host
                relays.getOrPut(url) { StrictRelay(limits[url]) }.connect(request, listener)
            }
        },
        scope = scope,
        monotonicClockMs = { nowMs },
        awaitTorRoute = { true },
        backgroundStateFlow = MutableStateFlow(false)
    )

    @After
    fun tearDown() {
        NostrRelayManager.clearPendingGiftWraps()
        LiveLocationPrivacyGate.update(false)
        scope.cancel()
    }

    private fun connect(vararg urls: String) {
        manager.connect()
        pass(0)
        urls.forEach { relays.getValue(it).open() }
        pass(0)
    }

    private fun pass(ms: Long) {
        dispatcher.scheduler.advanceTimeBy(ms)
        dispatcher.scheduler.runCurrent()
    }

    private var made = 0
    private fun event() = NostrEvent(
        pubkey = identity.publicKeyHex,
        createdAt = 1_700_000_000,
        kind = NostrKind.GIFT_WRAP,
        tags = listOf(listOf("p", identity.publicKeyHex)),
        content = "${made++}"
    ).sign(identity.privateKeyHex)

    @Test
    fun `everything arrives at a strict relay and at once at the others`() {
        limits[strictUrl] = 20
        connect(strictUrl, easyUrl)
        val events = List(28) { event() }
        events.forEach { manager.sendEvent(it, listOf(strictUrl, easyUrl)) }
        pass(0)
        assertEquals(events.map { it.id }, relays.getValue(easyUrl).accepted)
        pass(5 * 60_000)
        val strict = relays.getValue(strictUrl)
        assertEquals(events.map { it.id }.toSet(), strict.accepted.toSet())
        assertEquals(events.size, strict.accepted.size)
        assertTrue("refused ${strict.refused} times", strict.refused <= 10)
    }

    @Test
    fun `a steady stream of events does not get us refused for long`() {
        limits[strictUrl] = 15
        connect(strictUrl)
        repeat(30) {
            repeat(10) { manager.sendEvent(event(), listOf(strictUrl), ttlMs = 60_000) }
            pass(20_000)
        }
        val strict = relays.getValue(strictUrl)
        // Of 300 events in ten minutes, sent one after the other as before, 150 would be refused.
        assertTrue("refused ${strict.refused} times", strict.refused < 40)
        assertTrue("accepted ${strict.accepted.size}", strict.accepted.size > 60)
    }

    @Test
    fun `what is refused everywhere is left to the caller, who tries again`() {
        limits[strictUrl] = 0
        connect(strictUrl)
        val results = mutableListOf<Boolean>()
        manager.sendEventConfirmed(event()) { results += it }
        pass(5 * 60_000)
        assertEquals(listOf(false), results)
        assertEquals(1, relays.getValue(strictUrl).refused)
    }

    @Test
    fun `a confirmed event that several relays refuse is not also sent again by us`() {
        limits[strictUrl] = 0
        limits[easyUrl] = 0
        connect(strictUrl, easyUrl)
        val results = mutableListOf<Boolean>()
        manager.sendEventConfirmed(event()) { results += it }
        pass(0)
        assertEquals(listOf(false), results)
        listOf(strictUrl, easyUrl).forEach { relays.getValue(it).perMinute = null }
        pass(5 * 60_000)
        listOf(strictUrl, easyUrl).forEach { url ->
            assertEquals(1, relays.getValue(url).refused)
            assertTrue(relays.getValue(url).accepted.isEmpty())
        }
    }

    @Test
    fun `a refused event is not sent again once its guard forbids it`() {
        limits[strictUrl] = 0
        connect(strictUrl)
        var isAllowed = true
        manager.sendEvent(event(), listOf(strictUrl), deliveryGuard = { isAllowed })
        pass(0)
        val relay = relays.getValue(strictUrl)
        assertEquals(1, relay.refused)
        relay.perMinute = null
        isAllowed = false
        pass(5 * 60_000)
        assertTrue(relay.accepted.isEmpty())
    }

    @Test
    fun `nothing about a live location goes out once that is turned off`() {
        limits[strictUrl] = 1
        connect(strictUrl)
        LiveLocationPrivacyGate.update(true)
        val token = requireNotNull(LiveLocationPrivacyGate.captureToken())
        val relay = relays.getValue(strictUrl)
        repeat(3) { manager.sendEvent(event(), listOf(strictUrl), liveLocationToken = token) }
        pass(0)
        assertEquals(1, relay.accepted.size)
        LiveLocationPrivacyGate.update(false)
        relay.perMinute = null
        pass(5 * 60_000)
        assertEquals(1, relay.accepted.size)
    }

    @Test
    fun `an event sent just as the relay opens goes out once`() {
        val ownScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val eager = newManager(ownScope)
        try {
            eager.subscribe(NostrFilter(kinds = listOf(NostrKind.TEXT_NOTE)), handler = {})
            eager.connect()
            val relay = relays.getValue(strictUrl)
            val event = event()
            val isBeingSent = CountDownLatch(1)
            val hasOpened = CountDownLatch(1)
            lateinit var sender: Thread
            // While the relay opens, which is when it asks for everything that waits.
            relay.onNextRequest = {
                relay.onNextEvent = {
                    isBeingSent.countDown()
                    assertTrue(hasOpened.await(5, TimeUnit.SECONDS))
                }
                sender = thread { eager.sendEvent(event, listOf(strictUrl)) }
                assertTrue(isBeingSent.await(5, TimeUnit.SECONDS))
            }
            relay.open()
            hasOpened.countDown()
            sender.join(5_000)
            assertFalse(sender.isAlive)
            assertEquals(listOf(event.id), relay.accepted)
        } finally {
            ownScope.cancel()
        }
    }

    @Test
    fun `an event is not lost when the relay it is for never opens`() {
        connect(strictUrl)
        val relay = relays.getValue(strictUrl)
        relay.drop()
        val connects = relay.connects
        while (relay.connects == connects) pass(1_000)
        val event = event()
        manager.sendEvent(event, listOf(strictUrl))
        pass(0)
        assertTrue(relay.accepted.isEmpty())
        relay.drop()
        while (relay.connects == connects + 1) pass(1_000)
        relay.open()
        pass(0)
        assertEquals(listOf(event.id), relay.accepted)
    }

    @Test
    fun `new events do not overtake those that waited for the connection`() {
        val older = List(RelaySendPacer.BURST + 10) { event() }
        older.forEach { manager.sendEvent(it, listOf(strictUrl)) }
        connect(strictUrl)
        val newer = List(5) { event() }
        newer.forEach { manager.sendEvent(it, listOf(strictUrl)) }
        pass(60_000)
        assertEquals((older + newer).map { it.id }, relays.getValue(strictUrl).accepted)
    }

    @Test
    fun `expired events do not use up the turns of the others`() {
        connect(strictUrl)
        repeat(RelaySendPacer.BURST) { manager.sendEvent(event(), listOf(strictUrl)) }
        repeat(RelaySendPacer.BURST) { manager.sendEvent(event(), listOf(strictUrl), ttlMs = 500) }
        val wanted = event()
        manager.sendEvent(wanted, listOf(strictUrl))
        pass(RelaySendPacer.INTERVAL_MS)
        val relay = relays.getValue(strictUrl)
        assertEquals(RelaySendPacer.BURST + 1, relay.accepted.size)
        assertEquals(wanted.id, relay.accepted.last())
    }

    @Test
    fun `one relay is enough to confirm and a refusal elsewhere is made up for later`() {
        limits[strictUrl] = 1
        connect(strictUrl, easyUrl)
        val results = mutableListOf<Boolean>()
        val events = List(2) { event() }
        events.forEach { event -> manager.sendEventConfirmed(event) { results += it } }
        pass(0)
        assertEquals(listOf(true, true), results)
        assertEquals(1, relays.getValue(strictUrl).refused)
        pass(3 * 60_000)
        assertEquals(events.map { it.id }.toSet(), relays.getValue(strictUrl).accepted.toSet())
        assertEquals(listOf(true, true), results)
    }

    @Test
    fun `what still waits for its turn survives a lost connection and goes out once`() {
        connect(strictUrl)
        val events = List(RelaySendPacer.BURST + 10) { event() }
        events.forEach { manager.sendEvent(it, listOf(strictUrl)) }
        pass(0)
        val relay = relays.getValue(strictUrl)
        assertEquals(RelaySendPacer.BURST, relay.accepted.size)
        relay.drop()
        pass(60_000)
        relay.open()
        pass(60_000)
        assertEquals(events.map { it.id }, relay.accepted)
    }

    @Test
    fun `a cancelled event does not go out when its turn comes`() {
        connect(strictUrl)
        repeat(RelaySendPacer.BURST) { manager.sendEvent(event(), listOf(strictUrl)) }
        val cancelled = event()
        manager.sendEvent(cancelled, listOf(strictUrl), owner = "someone")
        pass(0)
        manager.cancelPendingEvents("someone")
        pass(60_000)
        assertFalse(cancelled.id in relays.getValue(strictUrl).accepted)
    }

    @Test
    fun `a refused event goes out on the next connection if this one is lost first`() {
        limits[strictUrl] = 0
        connect(strictUrl)
        val event = event()
        manager.sendEvent(event, listOf(strictUrl))
        pass(0)
        val relay = relays.getValue(strictUrl)
        assertEquals(1, relay.refused)
        relay.drop()
        relay.perMinute = null
        pass(60_000)
        relay.open()
        pass(60_000)
        assertEquals(listOf(event.id), relay.accepted)
    }

    @Test
    fun `a refused event is not sent again once it expired`() = assertNotSentAgain(ttlMs = 1_000) {}

    @Test
    fun `a refused event is not sent again once it was cancelled`() =
        assertNotSentAgain(ttlMs = null) { manager.cancelPendingEvents("someone") }

    private fun assertNotSentAgain(ttlMs: Long?, afterRefusal: () -> Unit) {
        limits[strictUrl] = 0
        connect(strictUrl)
        manager.sendEvent(event(), listOf(strictUrl), owner = "someone", ttlMs = ttlMs)
        pass(0)
        val relay = relays.getValue(strictUrl)
        assertEquals(1, relay.refused)
        relay.perMinute = null
        afterRefusal()
        pass(5 * 60_000)
        assertTrue(relay.accepted.isEmpty())
    }

    @Test
    fun `what is only true right now is dropped rather than sent late`() {
        connect(strictUrl)
        repeat(2 * RelaySendPacer.BURST) { manager.sendEvent(event(), listOf(strictUrl)) }
        val presence = event()
        manager.sendEvent(presence, listOf(strictUrl), queueWhenOffline = false, priority = RelayPriority.BACKGROUND)
        pass(5 * 60_000)
        assertFalse(presence.id in relays.getValue(strictUrl).accepted)
        assertEquals(2 * RelaySendPacer.BURST, relays.getValue(strictUrl).accepted.size)
    }

    /** Takes [perMinute] events in any minute, or all if null. */
    private inner class StrictRelay(var perMinute: Int?) {
        val accepted = mutableListOf<String>()
        var refused = 0
        var connects = 0
        var onNextEvent: (() -> Unit)? = null
        var onNextRequest: (() -> Unit)? = null
        private val takenAtMs = mutableListOf<Long>()
        private var socket: Socket? = null

        fun connect(request: Request, listener: WebSocketListener): WebSocket =
            Socket(request, listener).also {
                socket = it
                connects++
            }

        fun open() = requireNotNull(socket).let {
            it.listener.onOpen(
                it,
                Response.Builder().request(it.request).protocol(Protocol.HTTP_1_1)
                    .code(101).message("Switching Protocols").build()
            )
        }

        fun drop() = requireNotNull(socket).let { it.listener.onFailure(it, IOException("dropped"), null) }

        private inner class Socket(val request: Request, val listener: WebSocketListener) : WebSocket {
            override fun request() = request
            override fun queueSize() = 0L
            override fun send(text: String): Boolean {
                val message = JsonParser.parseString(text).asJsonArray
                if (message[0].asString != "EVENT") {
                    onNextRequest?.let {
                        onNextRequest = null
                        it()
                    }
                    return true
                }
                onNextEvent?.let {
                    onNextEvent = null
                    it()
                }
                val id = message[1].asJsonObject["id"].asString
                takenAtMs.removeAll { nowMs - it >= 60_000 }
                val isTaken = perMinute?.let { takenAtMs.size < it } != false
                if (isTaken) {
                    takenAtMs += nowMs
                    accepted += id
                } else {
                    refused++
                }
                val reason = if (isTaken) "" else "rate-limited: you are noting too much"
                listener.onMessage(this, """["OK","$id",$isTaken,"$reason"]""")
                return true
            }
            override fun send(bytes: ByteString) = true
            override fun close(code: Int, reason: String?) = true
            override fun cancel() = Unit
        }
    }
}
