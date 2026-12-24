package com.bitchat.android.net

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import info.guardianproject.arti.ArtiException
import info.guardianproject.arti.ArtiLogListener
import info.guardianproject.arti.ArtiProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ArtiTorManagerRestartRobolectricTest {

    private val application: Application = ApplicationProvider.getApplicationContext()

    /** Records proxy calls; the first [failFirstStarts] starts throw a non-bind failure. */
    private class ProxyProbe(var failFirstStarts: Int = 0) {
        var duringStart: () -> Unit = {}
        var duringStop: () -> Unit = {}
        var startCalls = 0
            private set
        var running = false
            private set

        val proxy: ArtiProxy = mock {
            doAnswer {
                startCalls++
                duringStart()
                if (failFirstStarts > 0) {
                    failFirstStarts--
                    throw ArtiException("synthetic native failure")
                }
                running = true
                Unit
            }.on { start() }
            doAnswer {
                duringStop()
                running = false
                Unit
            }.on { stop() }
        }
    }

    @Test
    fun `failed start is retried and brings tor back up`() = withManager(
        probe = ProxyProbe(failFirstStarts = 1)
    ) { manager, probe ->
        manager.applyMode(application, TorMode.ON)

        advanceUntilIdle()

        assertEquals(2, probe.startCalls)
        assertTrue(probe.running)
        assertEquals(TorMode.ON, manager.statusFlow.value.mode)
        assertTrue(manager.statusFlow.value.running)
    }

    @Test
    fun `silent bootstrap restarts tor instead of leaving it stopped`() = withManager { manager, probe ->
        manager.applyMode(application, TorMode.ON)
        assertEquals(1, probe.startCalls)

        manager.makeBootstrapLookInactive()
        advanceUntilIdle()

        assertEquals(2, probe.startCalls)
        assertTrue(probe.running)
        assertEquals(TorMode.ON, manager.statusFlow.value.mode)
    }

    @Test
    fun `a start that keeps failing is never given up`() = withManager(
        probe = ProxyProbe(failFirstStarts = Int.MAX_VALUE)
    ) { manager, probe ->
        manager.applyMode(application, TorMode.ON)
        advanceTimeBy(DAY_MS)
        runCurrent()
        assertEquals(ArtiTorManager.TorState.ERROR, manager.statusFlow.value.state)
        assertFalse(manager.isProxyEnabled())
        assertNotNull("must stay fail closed", manager.currentSocksAddress())
        val attemptsPerDay = DAY_MS / ArtiTorManager.MAX_START_RETRY_MS
        assertTrue("retries must back off", probe.startCalls <= attemptsPerDay + 10)

        probe.failFirstStarts = 0
        advanceTimeBy(ArtiTorManager.MAX_START_RETRY_MS + 1)
        runCurrent()

        assertTrue(probe.running)
    }

    @Test
    fun `a failed start is retried at once when the network returns`() {
        val network = MutableStateFlow(true)
        withManager(ProxyProbe(failFirstStarts = Int.MAX_VALUE), network) { manager, probe ->
            manager.init(application)
            advanceTimeBy(DAY_MS)
            network.value = false
            runCurrent()
            probe.failFirstStarts = 0
            val attempts = probe.startCalls

            network.value = true
            runCurrent()

            assertEquals(attempts + 1, probe.startCalls)
            assertTrue(probe.running)
        }
    }

    @Test
    fun `the network returning during a start that fails is not missed`() = withManager(
        probe = ProxyProbe(failFirstStarts = Int.MAX_VALUE)
    ) { manager, probe ->
        manager.applyMode(application, TorMode.ON)
        advanceTimeBy(DAY_MS)
        probe.duringStart = {
            probe.duringStart = {}
            probe.failFirstStarts = 1
            manager.onNetworkAvailabilityChanged(false)
            manager.onNetworkAvailabilityChanged(true)
        }
        val attempts = probe.startCalls

        while (probe.startCalls == attempts) {
            advanceTimeBy(1L)
            runCurrent()
        }

        assertTrue("tried again without waiting", probe.running)
    }

    @Test
    fun `several requests to restart the same run restart it once`() = withManager { manager, probe ->
        manager.applyMode(application, TorMode.ON)
        manager.makeBootstrapLookInactive()
        // Each line arms the watchdog anew. Two of them asking is what a lost cancellation causes.
        repeat(2) {
            manager.loseWatchdogJob()
            manager.logListener().onLogLine("synthetic progress")
            manager.makeBootstrapLookInactive()
        }

        advanceTimeBy(ArtiTorManager.INACTIVITY_TIMEOUT_MS + 1)
        runCurrent()

        assertEquals(2, probe.startCalls)
    }

    @Test
    fun `last output of a run that is being stopped does not make the next one look ready`() =
        withManager { manager, probe ->
            manager.applyMode(application, TorMode.ON)
            probe.duringStop = { manager.logListener().onLogLine(ArtiLogLines.GUARD_USABLE) }
            var readyDuringStart: Boolean? = null
            probe.duringStart = { readyDuringStart = manager.isProxyEnabled() }

            manager.makeBootstrapLookInactive()
            advanceTimeBy(ArtiTorManager.INACTIVITY_TIMEOUT_MS + 1)
            runCurrent()

            assertEquals(false, readyDuringStart)
        }

    @Test
    fun `late output does not make a failed start look ready`() = withManager(
        probe = ProxyProbe(failFirstStarts = Int.MAX_VALUE)
    ) { manager, _ ->
        manager.applyMode(application, TorMode.ON)

        manager.logListener().onLogLine(ArtiLogLines.GUARD_USABLE)

        assertEquals(ArtiTorManager.TorState.ERROR, manager.statusFlow.value.state)
        assertFalse(manager.isProxyEnabled())
    }

    @Test
    fun `clients are reset once however many starts it took`() = withManager { manager, probe ->
        manager.applyMode(application, TorMode.ON)
        repeat(3) {
            manager.makeBootstrapLookInactive()
            advanceTimeBy(ArtiTorManager.INACTIVITY_TIMEOUT_MS + 1)
            runCurrent()
        }
        assertTrue(probe.startCalls > 2)
        val before = manager.routeGeneration()

        manager.logListener().onLogLine(ArtiLogLines.GUARD_USABLE)
        runCurrent()

        assertTrue(manager.isProxyEnabled())
        assertEquals(before + 1, manager.routeGeneration())
    }

    @Test
    fun `turning tor off while a failed start waits for its retry leaves tor stopped`() = withManager(
        probe = ProxyProbe(failFirstStarts = Int.MAX_VALUE)
    ) { manager, probe ->
        manager.applyMode(application, TorMode.ON)
        manager.applyMode(application, TorMode.OFF)
        val attempts = probe.startCalls

        advanceTimeBy(DAY_MS)
        runCurrent()

        assertEquals(attempts, probe.startCalls)
        assertNull(manager.currentSocksAddress())
    }

    @Test
    fun `turning tor off during an automatic restart leaves tor stopped`() = withManager { manager, probe ->
        manager.applyMode(application, TorMode.ON)
        var off: Job? = null
        probe.duringStart = { off = launch { manager.applyMode(application, TorMode.OFF) } }
        manager.makeBootstrapLookInactive()

        advanceUntilIdle()
        assertEquals(2, probe.startCalls)
        checkNotNull(off).join()

        assertFalse(probe.running)
        assertEquals(TorMode.OFF, manager.statusFlow.value.mode)
        assertEquals(ArtiTorManager.TorState.OFF, manager.statusFlow.value.state)
        assertNull(manager.currentSocksAddress())
        assertFalse(manager.isProxyEnabled())
    }

    private fun withManager(
        probe: ProxyProbe = ProxyProbe(),
        network: Flow<Boolean> = flowOf(true),
        body: suspend TestScope.(ArtiTorManager, ProxyProbe) -> Unit
    ) = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        try {
            body(newManager(probe.proxy, scope, network), probe)
        } finally {
            scope.cancel()
        }
    }

    private fun newManager(proxy: ArtiProxy, scope: CoroutineScope, network: Flow<Boolean>): ArtiTorManager {
        val manager = ArtiTorManager(
            appScope = scope,
            proxyFactory = { _, _, _ -> proxy },
            networkAvailabilityProvider = { network }
        )
        manager.setField("artiProxy", proxy)
        manager.setField("currentApplication", application)
        return manager
    }

    /** Backdates Arti's last log line, because the watchdog compares it against the wall clock. */
    private fun ArtiTorManager.makeBootstrapLookInactive() {
        val field = ArtiTorManager::class.java.getDeclaredField("lastLogTime")
        field.isAccessible = true
        (field.get(this) as AtomicLong).set(0L)
    }

    private fun ArtiTorManager.logListener(): ArtiLogListener {
        val field = ArtiTorManager::class.java.getDeclaredField("artiLogListener")
        field.isAccessible = true
        return field.get(this) as ArtiLogListener
    }

    private fun ArtiTorManager.loseWatchdogJob() {
        val watchdog = ArtiTorManager::class.java.getDeclaredField("bootstrapWatchdog")
        watchdog.isAccessible = true
        val job = ArtiBootstrapWatchdog::class.java.getDeclaredField("inactivityJob")
        job.isAccessible = true
        job.set(watchdog.get(this), null)
    }

    private fun ArtiTorManager.setField(name: String, value: Any?) {
        val field = ArtiTorManager::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
