package com.bitchat.android.net

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import info.guardianproject.arti.ArtiException
import info.guardianproject.arti.ArtiProxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ArtiTorManagerBindRetryRobolectricTest {

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val requestedPorts = mutableListOf<Int>()
    private var nextBoundPort = 43100
    private var failBind = false
    private var listeningPort: Int? = null

    @Before
    fun startWithTorOff() {
        TorPreferenceManager.set(application, TorMode.OFF)
    }

    @After
    fun restoreDefaultTorMode() {
        OkHttpProvider.configureSocksAuth(0, null)
        TorPreferenceManager.set(application, TorMode.ON)
    }

    @Test
    fun `proxy requests ephemeral port 0 and publishes bound port only after start succeeds`() = runTest {
        val manager = managerWithTorOn()

        assertEquals(listOf(ArtiTorManager.EPHEMERAL_SOCKS_PORT), requestedPorts)
        assertEquals(43101, listeningPort)
        assertEquals(43101, manager.currentSocksAddress()?.port)
        assertEquals(43101, manager.statusFlow.value.socksPort)
    }

    @Test
    fun `tor off and on rotates ephemeral port and clears socksAddr when stopped`() = runTest {
        val manager = managerWithTorOn()
        assertEquals(43101, manager.currentSocksAddress()?.port)

        manager.applyMode(application, TorMode.OFF)
        assertNull(manager.currentSocksAddress())
        manager.applyMode(application, TorMode.ON)

        assertEquals(43102, listeningPort)
        assertEquals(43102, manager.currentSocksAddress()?.port)
    }

    @Test
    fun `failed bind stays fail closed on port 0 instead of advertising squattable port`() = runTest {
        failBind = true

        val manager = managerWithTorOn()

        assertNull(listeningPort)
        assertEquals(ArtiTorManager.TorState.ERROR, manager.statusFlow.value.state)
        assertFalse(manager.statusFlow.value.running)
        assertNull(manager.statusFlow.value.socksPort)
        assertFalse(manager.isProxyEnabled())
        assertEquals(ArtiTorManager.FAIL_CLOSED_SOCKS_ADDRESS, manager.currentSocksAddress())
    }

    @Test
    fun `tor starts by itself on scheduled retry after transient bind failure`() = runTest {
        failBind = true
        val manager = managerWithTorOn()
        failBind = false

        advanceTimeBy(ArtiTorManager.FIRST_START_RETRY_MS + 1)
        runCurrent()

        assertEquals(43101, listeningPort)
        assertEquals(43101, manager.currentSocksAddress()?.port)
    }

    private suspend fun TestScope.managerWithTorOn(): ArtiTorManager {
        val manager = ArtiTorManager(
            appScope = backgroundScope,
            proxyFactory = { _, socksPort, _ -> fakeProxy(socksPort) }
        )
        manager.init(application)
        runCurrent()
        manager.applyMode(application, TorMode.ON)
        return manager
    }

    private fun fakeProxy(requestedPort: Int): ArtiProxy {
        val proxy = mock<ArtiProxy>()
        var boundPort = 0
        var secret: String? = null
        whenever(proxy.boundSocksPort).doAnswer { boundPort }
        whenever(proxy.activeAuthSecret).doAnswer { secret }
        doAnswer {
            requestedPorts += requestedPort
            if (failBind) {
                boundPort = 0
                secret = null
                throw ArtiException("Failed to bind SOCKS proxy to port $requestedPort")
            }
            boundPort = ++nextBoundPort
            secret = "secret-$boundPort"
            listeningPort = boundPort
            null
        }.whenever(proxy).start()
        doAnswer {
            if (listeningPort == boundPort) listeningPort = null
            boundPort = 0
            secret = null
            null
        }.whenever(proxy).stop()
        return proxy
    }
}
