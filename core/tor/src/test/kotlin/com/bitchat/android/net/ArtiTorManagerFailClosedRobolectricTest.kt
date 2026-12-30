package com.bitchat.android.net

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import info.guardianproject.arti.ArtiLogListener
import info.guardianproject.arti.ArtiProxy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ArtiTorManagerFailClosedRobolectricTest {

    private val application: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        TorPreferenceManager.set(application, TorMode.ON)
    }

    @After
    fun tearDown() {
        OkHttpProvider.configureSocksAuth(0, null)
        TorPreferenceManager.set(application, TorMode.ON)
    }

    @Test
    fun `cold start before init fails closed without returning direct route`() = runTest {
        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, _ -> mock<ArtiProxy>() }
        )

        assertNotNull("Uninitialized Tor manager must fail closed", manager.currentSocksAddress())
        assertFalse(manager.isProxyEnabled())

        val routeReady = async { manager.awaitSelectedRoute(100L) }
        advanceTimeBy(150L)
        runCurrent()
        assertFalse(
            "awaitSelectedRoute must not return true before init resolves Tor mode",
            routeReady.await()
        )
    }

    @Test
    fun `failed init keeps routing fail closed and does not mark initialized`() = runTest {
        var attempts = 0
        val proxy = mock<ArtiProxy>()
        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, _ ->
                attempts++
                if (attempts == 1) {
                    throw RuntimeException("synthetic Arti init failure")
                }
                proxy
            }
        )

        runCatching { manager.init(application) }

        assertNotNull("Failed init must stay fail closed", manager.currentSocksAddress())
        assertFalse(manager.isProxyEnabled())

        val routeReady = async { manager.awaitSelectedRoute(100L) }
        advanceTimeBy(150L)
        runCurrent()
        assertFalse("Failed init must not wake route waiters as direct", routeReady.await())

        manager.init(application)
        assertEquals(2, attempts)
    }

    @Test
    fun `shutdownForExit stops Arti while keeping route fail closed and waking waiters with false`() = runTest {
        val proxy = mock<ArtiProxy> {
            on { boundSocksPort } doReturn 45120
            on { activeAuthSecret } doReturn "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        }
        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, _ -> proxy }
        )
        manager.init(application)
        runCurrent()

        val routeReady = async { manager.awaitSelectedRoute(5_000L) }
        runCurrent()

        clearInvocations(proxy)
        val shutdown = async { manager.shutdownForExit() }
        runCurrent()

        assertFalse("shutdownForExit must wake awaitSelectedRoute with false", routeReady.await())
        assertEquals(ArtiTorManager.FAIL_CLOSED_SOCKS_ADDRESS, manager.currentSocksAddress())
        assertFalse(manager.isProxyEnabled())

        runCurrent()
        shutdown.await()

        verify(proxy).stop()
        assertEquals(ArtiTorManager.FAIL_CLOSED_SOCKS_ADDRESS, manager.currentSocksAddress())
        assertFalse("Post-shutdown awaitSelectedRoute must return false immediately", manager.awaitSelectedRoute(100L))
    }

    @Test
    fun `init with TorMode OFF resolves cold start waiters to direct route`() = runTest {
        TorPreferenceManager.set(application, TorMode.OFF)
        var capturedListener: ArtiLogListener? = null
        val proxy = mock<ArtiProxy>()
        doAnswer {
            capturedListener?.onLogLine("AMEx: state changed to Stopped")
            null
        }.whenever(proxy).stop()
        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, listener ->
                capturedListener = listener
                proxy
            }
        )

        val routeReady = async { manager.awaitSelectedRoute(5_000L) }
        runCurrent()
        assertFalse(routeReady.isCompleted)

        manager.init(application)
        runCurrent()

        assertTrue("Explicit TorMode.OFF must resolve cold-start route waiters", routeReady.await())
        assertNull(manager.currentSocksAddress())
    }

    @Test
    fun `unstarted or failed proxy stays on fail closed port 0 instead of squattable fixed port`() = runTest {
        var started = false
        val proxy = mock<ArtiProxy>()
        doAnswer {
            started = true
            throw info.guardianproject.arti.ArtiException("Failed to bind SOCKS proxy")
        }.whenever(proxy).start()
        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, _ -> proxy }
        )

        manager.init(application)
        assertEquals(ArtiTorManager.FAIL_CLOSED_SOCKS_ADDRESS, manager.currentSocksAddress())
        runCurrent()
        assertTrue(started)
        assertEquals(ArtiTorManager.FAIL_CLOSED_SOCKS_ADDRESS, manager.currentSocksAddress())
        assertNull(manager.statusFlow.value.socksPort)
    }

    @Test
    fun `shutdownForExit racing an in-flight proxy start never publishes bound port or credentials`() = runTest {
        val enteredStart = java.util.concurrent.CountDownLatch(1)
        val releaseStart = java.util.concurrent.CountDownLatch(1)
        val applyFinished = java.util.concurrent.CountDownLatch(1)
        var capturedListener: ArtiLogListener? = null
        val proxy = mock<ArtiProxy> {
            on { boundSocksPort } doReturn 45120
            on { activeAuthSecret } doReturn "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        }
        doAnswer {
            enteredStart.countDown()
            assertTrue(releaseStart.await(5, java.util.concurrent.TimeUnit.SECONDS))
            capturedListener?.onLogLine("We have found that guard [scrubbed] is usable.")
            null
        }.whenever(proxy).start()

        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, listener ->
                capturedListener = listener
                proxy
            }
        )
        val startThread = Thread {
            runBlocking {
                manager.applyMode(application, TorMode.ON)
            }
            applyFinished.countDown()
        }.apply { start() }

        try {
            assertTrue(enteredStart.await(5, java.util.concurrent.TimeUnit.SECONDS))
            clearInvocations(proxy)

            val postStoppingStatuses = java.util.concurrent.CopyOnWriteArrayList<ArtiTorManager.TorStatus>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                manager.statusFlow.collect { status -> postStoppingStatuses += status }
            }
            postStoppingStatuses.clear()

            // Runs synchronously through synchronized(this) -> STOPPING, then suspends on applyMutex
            // on StandardTestDispatcher so stopArtiInternal() cannot run until runCurrent() below.
            val shutdown = async(start = CoroutineStart.UNDISPATCHED) { manager.shutdownForExit() }
            assertEquals(ArtiTorManager.TorState.STOPPING, manager.statusFlow.value.state)

            releaseStart.countDown()
            assertTrue(applyFinished.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // startArti() has returned, while shutdownForExit() has NOT run stopArtiInternal() yet.
            verify(proxy, never()).stop()
            assertEquals(ArtiTorManager.FAIL_CLOSED_SOCKS_ADDRESS, manager.currentSocksAddress())
            assertNull(manager.statusFlow.value.socksPort)
            assertFalse(manager.isProxyEnabled())
            assertTrue(
                postStoppingStatuses.none {
                    it.socksPort != null || it.state == ArtiTorManager.TorState.RUNNING
                }
            )
            assertNull(
                java.net.Authenticator.requestPasswordAuthentication(
                    "127.0.0.1",
                    java.net.InetAddress.getLoopbackAddress(),
                    45120,
                    "SOCKS5",
                    "SOCKS authentication",
                    null
                )
            )

            runCurrent()
            shutdown.await()
            collector.cancel()

            verify(proxy).stop()
            assertEquals(ArtiTorManager.FAIL_CLOSED_SOCKS_ADDRESS, manager.currentSocksAddress())
            assertEquals(ArtiTorManager.TorState.OFF, manager.statusFlow.value.state)
            assertTrue(
                postStoppingStatuses.none {
                    it.socksPort != null || it.state == ArtiTorManager.TorState.RUNNING
                }
            )
        } finally {
            releaseStart.countDown()
            startThread.join(5_000L)
        }
    }
}
