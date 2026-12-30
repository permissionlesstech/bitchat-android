package com.bitchat.android.net

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.net.TorCircuitHealthPolicy.Companion.FIRST_RESTART_AFTER_MS
import info.guardianproject.arti.ArtiLogListener
import info.guardianproject.arti.ArtiProxy
import java.net.InetSocketAddress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner

/** Drives [ArtiTorManager] with the log lines Arti writes while its circuits work or fail. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ArtiTorManagerCircuitHealthRobolectricTest {

    private val application: Application = ApplicationProvider.getApplicationContext()
    private lateinit var listener: ArtiLogListener
    private var startCalls = 0
    private var duringStart: () -> Unit = {}

    private val proxy: ArtiProxy = mock {
        doAnswer { 45120 }.on { boundSocksPort }
        doAnswer { "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef" }.on { activeAuthSecret }
        doAnswer {
            startCalls++
            duringStart()
            Unit
        }.on { start() }
    }

    @Before
    fun setUp() = TorPreferenceManager.set(application, TorMode.ON)

    @After
    fun tearDown() {
        OkHttpProvider.configureSocksAuth(0, null)
        TorPreferenceManager.set(application, TorMode.ON)
    }

    @Test
    fun `a destination that always refuses while others work leaves tor alone`() = withRunningTor { tor ->
        repeat(HOUR_OF_ATTEMPTS) {
            attempt("dead.example", ArtiLogLines.REFUSED_BY_DESTINATION)
            attempt("relay.example", ArtiLogLines.CONNECTED)
            advance(ATTEMPT_INTERVAL_MS)
            assertTrue(tor.statusFlow.value.isConnected)
        }
        assertEquals("tor must not be restarted", 1, startCalls)
    }

    @Test
    fun `a destination that always refuses with no other traffic leaves tor alone`() = withRunningTor { tor ->
        repeat(HOUR_OF_ATTEMPTS) {
            attempt("dead.example", ArtiLogLines.REFUSED_BY_DESTINATION)
            advance(ATTEMPT_INTERVAL_MS)
            assertTrue(tor.statusFlow.value.isConnected)
        }
        assertEquals("tor must not be restarted", 1, startCalls)
    }

    @Test
    fun `a destination that never answers leaves tor alone`() = withRunningTor { tor ->
        repeat(HOUR_OF_ATTEMPTS) {
            attempt("dead.example", ArtiLogLines.EXIT_TIMEOUT)
            advance(ATTEMPT_INTERVAL_MS)
            assertTrue(tor.statusFlow.value.isConnected)
        }
        assertEquals("tor must not be restarted", 1, startCalls)
    }

    @Test
    fun `a network that dies under open circuits stops reporting connected`() = withRunningTor { tor ->
        repeat(3) {
            attempt("a.example", ArtiLogLines.EXIT_TIMEOUT)
            attempt("b.example", ArtiLogLines.EXIT_TIMEOUT)
            advance(ATTEMPT_INTERVAL_MS)
        }
        assertFalse(tor.statusFlow.value.isConnected)
        assertEquals("a short outage is Arti's to repair", 1, startCalls)
    }

    @Test
    fun `losing every circuit stops reporting connected without restarting tor`() = withRunningTor { tor ->
        failAttemptsFor(ONE_MINUTE_MS)

        assertFalse(tor.statusFlow.value.isConnected)
        assertEquals("a short outage is Arti's to repair", 1, startCalls)
    }

    @Test
    fun `an outage keeps callers on the tor route so they can notice the recovery`() = withRunningTor { tor ->
        failAttemptsFor(ONE_MINUTE_MS)

        assertTrue(tor.awaitSelectedRoute(timeoutMs = 0L))
        assertTorIsTheOnlyRoute(tor)
    }

    @Test
    fun `an answer from any exit reports connected again`() = withRunningTor { tor ->
        failAttemptsFor(ONE_MINUTE_MS)
        assertFalse(tor.statusFlow.value.isConnected)

        attempt("dead.example", ArtiLogLines.REFUSED_BY_DESTINATION)

        assertTrue(tor.statusFlow.value.isConnected)
        assertEquals(1, startCalls)
    }

    @Test
    fun `a restart in a long outage does not report connected until an exit answers`() = withRunningTor { tor ->
        failAttemptsFor(FIRST_RESTART_AFTER_MS + ONE_MINUTE_MS)
        assertEquals("a long outage earns one restart", 2, startCalls)

        completeStartup()
        assertEquals(ArtiTorManager.TorState.RUNNING, tor.statusFlow.value.state)
        assertFalse("startup lines are not evidence", tor.statusFlow.value.isConnected)

        attempt("relay.example", ArtiLogLines.CONNECTED)
        assertTrue(tor.statusFlow.value.isConnected)
    }

    @Test
    fun `callers wait for a restart instead of being sent to a closed port`() = withRunningTor { tor ->
        duringStart = {
            assertFalse(tor.isProxyEnabled())
            assertTorIsTheOnlyRoute(tor)
        }
        failAttemptsFor(FIRST_RESTART_AFTER_MS + ONE_MINUTE_MS)
        assertEquals(2, startCalls)
    }

    @Test
    fun `progress that arti reports before its start call returns is not lost`() = withRunningTor { tor ->
        duringStart = {
            listener.onLogLine(ArtiLogLines.SOCKS_FUNCTIONAL)
            listener.onLogLine(ArtiLogLines.GUARD_USABLE)
        }
        failAttemptsFor(FIRST_RESTART_AFTER_MS + ONE_MINUTE_MS)
        assertEquals(2, startCalls)
        assertTrue(tor.isProxyEnabled())
    }

    @Test
    fun `a fatal arti error is not shown as connected`() = withRunningTor { tor ->
        listener.onLogLine("Another process has the lock on our state files")
        assertFalse(tor.statusFlow.value.isConnected)
        assertFalse(tor.isProxyEnabled())
    }

    @Test
    fun `attempts made without a network do not hide a later outage`() = withRunningTor { tor ->
        networkAvailable.value = false
        runCurrent()
        repeat(20) { attempt("upload.example", ArtiLogLines.EXIT_TIMEOUT) }
        networkAvailable.value = true
        runCurrent()

        listOf("a", "b", "c").forEach {
            attempt("$it.example", ArtiLogLines.EXIT_TIMEOUT)
            advance(ATTEMPT_INTERVAL_MS)
        }

        assertFalse(tor.statusFlow.value.isConnected)
    }

    @Test
    fun `no direct route appears while an outage restarts tor`() = withRunningTor { tor ->
        repeat(HOUR_OF_ATTEMPTS) {
            failAttemptsFor(ATTEMPT_INTERVAL_MS)
            assertTorIsTheOnlyRoute(tor)
            if (startCalls > 1) completeStartup()
            assertTorIsTheOnlyRoute(tor)
        }
        assertTrue("the outage must include a restart", startCalls > 1)
    }

    @Test
    fun `losing the network stops reporting connected without any attempt`() = withRunningTor { tor ->
        networkAvailable.value = false
        runCurrent()
        assertFalse(tor.statusFlow.value.isConnected)
        assertTorIsTheOnlyRoute(tor)

        networkAvailable.value = true
        runCurrent()
        assertTrue(tor.statusFlow.value.isConnected)
    }

    @Test
    fun `failures without a network are not blamed on tor`() = withRunningTor { tor ->
        networkAvailable.value = false
        runCurrent()
        failAttemptsFor(FIRST_RESTART_AFTER_MS + ONE_MINUTE_MS)

        assertEquals(TorCircuitHealth.WORKING, tor.statusFlow.value.circuits.health)
        assertEquals("a restart cannot bring the network back", 1, startCalls)
    }

    @Test
    fun `an outage that was there before the network went is not forgotten`() = withRunningTor { tor ->
        failAttemptsFor(ONE_MINUTE_MS)
        networkAvailable.value = false
        runCurrent()
        networkAvailable.value = true
        runCurrent()

        assertFalse(tor.statusFlow.value.isConnected)
    }

    @Test
    fun `one unexplained failure asks for more attempts but still reports connected`() = withRunningTor { tor ->
        attempt("relay.example", ArtiLogLines.EXIT_TIMEOUT)
        assertEquals(TorCircuitHealth.IN_DOUBT, tor.statusFlow.value.circuits.health)
        assertTrue(tor.statusFlow.value.isConnected)

        attempt("dead.example", ArtiLogLines.REFUSED_BY_DESTINATION)
        assertEquals(TorCircuitHealth.WORKING, tor.statusFlow.value.circuits.health)
    }

    @Test
    fun `turning tor off and on forgets an earlier outage`() = withRunningTor { tor ->
        failAttemptsFor(ONE_MINUTE_MS)

        tor.applyMode(application, TorMode.OFF)
        assertEquals(TorCircuitHealth.WORKING, tor.statusFlow.value.circuits.health)
        tor.applyMode(application, TorMode.ON)
        completeStartup()

        assertTrue(tor.statusFlow.value.isConnected)
    }

    private var nowMs = 1_000L
    private val networkAvailable = MutableStateFlow(true)

    private fun withRunningTor(body: suspend TestScope.(ArtiTorManager) -> Unit) = runTest {
        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, logListener ->
                listener = logListener
                proxy
            },
            networkAvailabilityProvider = { networkAvailable }
        )
        manager.circuitHealthClock = { nowMs }
        manager.init(application)
        advance(STARTUP_MS)
        completeStartup()
        assertTrue(manager.statusFlow.value.isConnected)
        assertEquals(1, startCalls)
        body(manager)
    }

    private fun TestScope.completeStartup() {
        listener.onLogLine(ArtiLogLines.SOCKS_FUNCTIONAL)
        listener.onLogLine(ArtiLogLines.GUARD_USABLE)
        runCurrent()
    }

    private fun attempt(host: String, outcomeLine: String) {
        listener.onLogLine(ArtiLogLines.started(host))
        listener.onLogLine(outcomeLine)
    }

    private fun TestScope.failAttemptsFor(durationMs: Long) {
        val until = nowMs + durationMs
        while (nowMs < until) {
            attempt("relay.example", ArtiLogLines.NO_CIRCUIT)
            listener.onLogLine(ArtiLogLines.NO_CIRCUIT_ECHO)
            advance(ATTEMPT_INTERVAL_MS)
        }
    }

    private fun TestScope.advance(durationMs: Long) {
        nowMs += durationMs
        advanceTimeBy(durationMs)
        runCurrent()
    }

    private fun assertTorIsTheOnlyRoute(tor: ArtiTorManager) {
        val address = tor.currentSocksAddress()
        assertTrue("Tor route must stay on a non-null loopback SOCKS address", address != null && address.address.isLoopbackAddress)
    }

    private companion object {
        const val STARTUP_MS = 10_000L
        const val ATTEMPT_INTERVAL_MS = 15_000L
        const val ONE_MINUTE_MS = 60_000L
        const val HOUR_OF_ATTEMPTS = 240
    }
}
