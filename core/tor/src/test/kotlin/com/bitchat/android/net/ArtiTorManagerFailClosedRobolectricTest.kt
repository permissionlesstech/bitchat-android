package com.bitchat.android.net

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import info.guardianproject.arti.ArtiLogListener
import info.guardianproject.arti.ArtiProxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
import org.mockito.kotlin.mock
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
        val proxy = mock<ArtiProxy>()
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

        advanceTimeBy(2 * ArtiTorManager.STOP_TIMEOUT_MS + 1_000L)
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
}
