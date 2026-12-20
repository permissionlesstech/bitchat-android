package com.bitchat.android.nostr

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A route change resets the relays by disconnecting and connecting again. A panic that arrives
 * while that reset is under way must still leave the relays offline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class NostrRelayPanicDuringRouteChangeTest {
    private val dispatcher = StandardTestDispatcher()
    private val sockets = RecordingSocketClient()
    private val manager = newRelayManager(
        clients = object : NostrHttpClients {
            override fun httpClient() = error("not called")
            override fun webSocketClient() = sockets
            override val routeChanges = emptyFlow<Unit>()
            override fun routeGeneration() = 0L
            override suspend fun awaitRoute(timeoutMs: Long) = true
        },
        dispatcher = dispatcher,
    )

    @Test
    fun `a panic that arrives during a route-change reset leaves the relays offline`() {
        manager.connect()
        dispatcher.scheduler.runCurrent()
        val before = sockets.opened.toList()
        assertEquals(NostrRelayManager.defaultRelays().size, before.size)

        // The panic arrives on its own thread after the reset has started disconnecting and before
        // it reconnects. The reset goes on once the panic has either finished or is waiting for it.
        var panic: Thread? = null
        sockets.duringNextClose = {
            val started = thread { manager.clearAllOnPanic() }
            panic = started
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (started.state != Thread.State.TERMINATED && started.state != Thread.State.BLOCKED) {
                check(System.nanoTime() < deadline) { "the panic neither ran nor waited" }
                Thread.onSpinWait()
            }
        }
        manager.resetAllConnections()
        panic!!.join(TimeUnit.SECONDS.toMillis(10))
        assertFalse("the panic never finished", panic!!.isAlive)
        dispatcher.scheduler.advanceTimeBy(60_000)
        dispatcher.scheduler.runCurrent()

        assertTrue(before.all { it.closed })
        assertEquals("relays came back during the panic", before, sockets.opened.toList())
        assertFalse(manager.isConnected.value)
    }
}
