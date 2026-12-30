package com.bitchat.android.net

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import info.guardianproject.arti.ArtiLogListener
import info.guardianproject.arti.ArtiProxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ArtiTorManagerDormantRobolectricTest {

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

    private fun newProxyMock(): ArtiProxy = mock {
        on { boundSocksPort } doReturn 45120
        on { activeAuthSecret } doReturn "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }

    @Test
    fun `backgrounding after bootstrap transitions Arti to soft dormant and foregrounding wakes it`() = runTest {
        val isBackground = MutableStateFlow(false)
        val dormantCalls = mutableListOf<Boolean>()
        var capturedListener: ArtiLogListener? = null
        val proxy = newProxyMock()
        doAnswer { inv ->
            dormantCalls += inv.getArgument<Boolean>(0)
            Unit
        }.whenever(proxy).setDormant(any())

        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, listener ->
                capturedListener = listener
                proxy
            },
            backgroundStateProvider = { isBackground },
            backgroundDormantDelayMs = 15_000L
        )
        manager.init(application)
        advanceTimeBy(10_000L)
        runCurrent()

        capturedListener?.onLogLine("Sufficiently bootstrapped; system SOCKS now functional")
        capturedListener?.onLogLine("We have found that guard [scrubbed] is usable.")
        runCurrent()
        assertTrue(manager.isProxyEnabled())
        assertEquals(emptyList<Boolean>(), dormantCalls)

        isBackground.value = true
        runCurrent()
        advanceTimeBy(14_999L)
        runCurrent()
        assertEquals(emptyList<Boolean>(), dormantCalls)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(true), dormantCalls)
        assertTrue(manager.isProxyEnabled())

        isBackground.value = false
        runCurrent()
        assertEquals(listOf(true, false), dormantCalls)
    }

    @Test
    fun `brief background trip cancelled before delay never toggles dormant mode`() = runTest {
        val isBackground = MutableStateFlow(false)
        val dormantCalls = mutableListOf<Boolean>()
        var capturedListener: ArtiLogListener? = null
        val proxy = newProxyMock()
        doAnswer { inv ->
            dormantCalls += inv.getArgument<Boolean>(0)
            Unit
        }.whenever(proxy).setDormant(any())

        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, listener ->
                capturedListener = listener
                proxy
            },
            backgroundStateProvider = { isBackground },
            backgroundDormantDelayMs = 15_000L
        )
        manager.init(application)
        advanceTimeBy(10_000L)
        runCurrent()
        capturedListener?.onLogLine("We have found that guard [scrubbed] is usable.")
        runCurrent()

        isBackground.value = true
        advanceTimeBy(5_000L)
        runCurrent()
        isBackground.value = false
        advanceTimeBy(30_000L)
        runCurrent()

        assertEquals(emptyList<Boolean>(), dormantCalls)
    }

    @Test
    fun `bootstrapping while already backgrounded enters soft dormant once guard is usable`() = runTest {
        val isBackground = MutableStateFlow(true)
        val dormantCalls = mutableListOf<Boolean>()
        var capturedListener: ArtiLogListener? = null
        val proxy = newProxyMock()
        doAnswer { inv ->
            dormantCalls += inv.getArgument<Boolean>(0)
            Unit
        }.whenever(proxy).setDormant(any())

        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, listener ->
                capturedListener = listener
                proxy
            },
            backgroundStateProvider = { isBackground },
            backgroundDormantDelayMs = 15_000L
        )
        manager.init(application)
        advanceTimeBy(10_000L)
        runCurrent()

        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(emptyList<Boolean>(), dormantCalls)

        capturedListener?.onLogLine("We have found that guard [scrubbed] is usable.")
        runCurrent()
        advanceTimeBy(15_000L)
        runCurrent()
        assertEquals(listOf(true), dormantCalls)
    }

    @Test
    fun `foreground wake racing with background timer always leaves Arti in normal mode`() = runTest {
        val isBackground = MutableStateFlow(false)
        val dormantCalls = mutableListOf<Boolean>()
        var capturedListener: ArtiLogListener? = null
        val proxy = newProxyMock()
        doAnswer { inv ->
            dormantCalls += inv.getArgument<Boolean>(0)
            Unit
        }.whenever(proxy).setDormant(any())

        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, listener ->
                capturedListener = listener
                proxy
            },
            backgroundStateProvider = { isBackground },
            backgroundDormantDelayMs = 15_000L
        )
        manager.init(application)
        advanceTimeBy(10_000L)
        runCurrent()
        capturedListener?.onLogLine("We have found that guard [scrubbed] is usable.")
        runCurrent()

        isBackground.value = true
        runCurrent()
        advanceTimeBy(15_000L)
        isBackground.value = false
        runCurrent()

        assertTrue(dormantCalls.isEmpty() || !dormantCalls.last())
    }

    @Test
    fun `applying TorMode OFF while post-bootstrap waiter finishes never republishes SOCKS address`() = runTest {
        val isBackground = MutableStateFlow(false)
        var capturedListener: ArtiLogListener? = null
        val proxy = newProxyMock()

        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, listener ->
                capturedListener = listener
                proxy
            },
            backgroundStateProvider = { isBackground },
            backgroundDormantDelayMs = 15_000L
        )
        manager.init(application)
        advanceTimeBy(10_000L)
        runCurrent()

        capturedListener?.onLogLine("We have found that guard [scrubbed] is usable.")
        manager.applyMode(application, TorMode.OFF)
        advanceTimeBy(10_000L)
        runCurrent()

        assertEquals(TorMode.OFF, manager.statusFlow.value.mode)
        assertEquals(ArtiTorManager.TorState.OFF, manager.statusFlow.value.state)
        assertNull("OFF must keep socksAddr null even when bootstrap waiter runs concurrently", manager.currentSocksAddress())
        assertFalse(manager.isProxyEnabled())
    }

    @Test
    fun `guard usable log on native callback thread does not deadlock with setDormant under dormantLock`() = runTest {
        val isBackground = MutableStateFlow(true)
        var capturedListener: ArtiLogListener? = null
        val callbackFinished = CountDownLatch(1)
        val proxy = newProxyMock()
        whenever(proxy.setDormant(any())).doAnswer { inv ->
            val dormant = inv.getArgument<Boolean>(0)
            if (!dormant) {
                val nativeThread = Thread {
                    capturedListener?.onLogLine("We have found that guard [scrubbed] is usable.")
                    callbackFinished.countDown()
                }
                nativeThread.start()
                assertTrue(
                    "JNI log callback blocked on dormantLock while setDormant holds it",
                    callbackFinished.await(1, TimeUnit.SECONDS)
                )
                nativeThread.join(1_000L)
            }
            Unit
        }

        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, _, listener ->
                capturedListener = listener
                proxy
            },
            backgroundStateProvider = { isBackground },
            backgroundDormantDelayMs = 15_000L
        )
        manager.init(application)
        advanceTimeBy(10_000L)
        runCurrent()
        capturedListener?.onLogLine("We have found that guard [scrubbed] is usable.")
        runCurrent()
        advanceTimeBy(15_000L)
        runCurrent()

        capturedListener?.onLogLine("Another process has the lock on our state files")

        isBackground.value = false
        runCurrent()
        assertEquals(0L, callbackFinished.count)
    }
}
