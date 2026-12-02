package com.bitchat.android.mesh

import com.bitchat.android.identity.scope.IdentityHolder
import com.bitchat.android.panic.testPanicMarker
import com.bitchat.android.identity.scope.IdentityTeardown
import com.bitchat.android.services.TestMeshStores
import dagger.Lazy
import com.bitchat.android.ui.debug.DebugSettingsManager
import com.bitchat.android.ui.debug.DebugPreferenceManager
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import javax.inject.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class BluetoothConnectionManagerTest {
    private lateinit var manager: BluetoothConnectionManager

    /** The process-wide debug settings the manager follows, with flows a test can count the followers of. */
    private val bleEnabled = MutableStateFlow(true)
    private val gattServerEnabled = MutableStateFlow(true)
    private val gattClientEnabled = MutableStateFlow(true)
    private val maxConnections = MutableStateFlow(8)
    private val debugSettings: DebugSettingsManager = mock {
        on { bleEnabled } doReturn bleEnabled
        on { gattServerEnabled } doReturn gattServerEnabled
        on { gattClientEnabled } doReturn gattClientEnabled
        on { maxConnectionsOverall } doReturn maxConnections
        on { maxServerConnections } doReturn maxConnections
        on { maxClientConnections } doReturn maxConnections
    }
    private val followed get() = listOf(bleEnabled, gattServerEnabled, gattClientEnabled, maxConnections)

    private fun awaitFollowers(flow: MutableStateFlow<*>, count: Int) = runBlocking {
        withTimeout(10_000) { flow.subscriptionCount.first { it == count } }
    }

    @Before
    fun setUp() {
        manager = BluetoothConnectionManager(
            RuntimeEnvironment.getApplication(),
            "0011223344556677",
            BluetoothPermissionManager(RuntimeEnvironment.getApplication(), requireLocation = true),
            null,
            PowerManager(
                RuntimeEnvironment.getApplication(),
                IdentityHolder({ error("no identity is built here") }, { emptyList() }, testPanicMarker()),
                TestMeshStores(RuntimeEnvironment.getApplication()).appStateStore.let { store -> Provider { store } },
                Dispatchers.Default,
            ),
            Lazy { debugSettings },
            DebugPreferenceManager(),
            TransferProgressManager(Dispatchers.IO, IdentityTeardown()),
        )
    }

    @After
    fun tearDown() {
        manager.stopServices()
    }

    @Test
    fun `inactive manager rejects a broadcast instead of reporting it queued`() {
        val packet = BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
            recipientID = null,
            timestamp = 1uL,
            payload = byteArrayOf(1),
            ttl = 7u
        )

        assertFalse(manager.broadcastPacket(RoutedPacket(packet)))
    }

    @Test
    fun `a manager that never started stops following the process-wide flows once stopped`() {
        awaitFollowers(bleEnabled, 1)
        awaitFollowers(gattServerEnabled, 1)
        awaitFollowers(gattClientEnabled, 1)
        // Followed once by each of the three limits the manager combines.
        awaitFollowers(maxConnections, 3)

        manager.stopServices()

        followed.forEach { awaitFollowers(it, 0) }
        // The power profile is followed on the same scope, which is cancelled last.
        runBlocking { withTimeout(10_000) { while (manager.isReusable()) yield() } }
        assertFalse(manager.isReusable())
    }

    @Test
    fun `stopping twice is harmless`() {
        manager.stopServices()
        manager.stopServices()

        followed.forEach { awaitFollowers(it, 0) }
    }
}
