package com.bitchat.android.mesh

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.identity.scope.IdentityTeardown
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.service.TransportBridgeService
import com.bitchat.android.service.testIdentityHolder
import com.bitchat.android.service.testMeshServiceHolder
import com.bitchat.android.services.TestMeshStores
import com.bitchat.android.services.VerificationService
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.ui.NotificationManager
import com.bitchat.android.ui.debug.DebugPreferenceManager
import com.bitchat.android.ui.debug.DebugSettingsManager
import dagger.Lazy
import java.util.concurrent.TimeUnit
import javax.inject.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A real [BluetoothMeshService] behind a real holder, ended while it is not running: Bluetooth is
 * off here unless a test turns it on, as it is for a mesh that never started on a phone. The
 * Keystore-backed collaborators are stubbed; every identifier is synthetic.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BluetoothMeshServiceDisposeTest {
    private companion object {
        const val SYNTHETIC_FINGERPRINT = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val constructionStubs = mutableListOf<MockedConstruction<*>>()
    private lateinit var encryption: MockedConstruction<EncryptionService>
    private val teardown = IdentityTeardown()
    private val serviceDispatcher = StandardTestDispatcher()
    private val debugSettings = DebugSettingsManager(DebugPreferenceManager())
    private val stores = TestMeshStores(app)
    private val powerManager = PowerManager(app, testIdentityHolder(), Provider { stores.appStateStore }, Dispatchers.Default)
    private lateinit var holder: MeshServiceHolder

    private fun newMesh() = BluetoothMeshService(
        context = app,
        appStateStore = stores.appStateStore,
        transportBridgeService = TransportBridgeService(),
        verificationService = VerificationService(),
        meshServiceHolder = holder,
        messageRouterHolder = mock(),
        meshGraphService = MeshGraphService(),
        debugSettingsManager = Lazy { debugSettings },
        debugPreferenceManager = DebugPreferenceManager(),
        seenMessageStore = Lazy { mock() },
        geohashAliasRegistry = stores.geohashAliases,
        spamFilter = SpamFilter(),
        contactDirectory = stores.contactDirectory,
        conversationListPreferences = mock(),
        peerFingerprintManager = PeerFingerprintManager(),
        favoritesPersistenceService = Lazy { stores.favorites },
        liveVoiceManager = Lazy { mock() },
        powerManager = powerManager,
        transferProgressManager = mock(),
        ioDispatcher = serviceDispatcher,
        teardown = teardown,
    )

    @Before
    fun setUp() {
        // Robolectric has no AndroidKeyStore, and these collaborators are not under test.
        encryption = Mockito.mockConstruction(EncryptionService::class.java) { mock, _ ->
            whenever(mock.getIdentityFingerprint()).thenReturn(SYNTHETIC_FINGERPRINT)
        }
        constructionStubs += encryption
        constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
        constructionStubs += Mockito.mockConstruction(SecureAuthenticatedPeerStateStore::class.java)
        holder = testMeshServiceHolder(teardown, newBluetooth = ::newMesh)
    }

    @After
    fun tearDown() {
        teardown.runAll()
        holder.meshService?.dispose()
        constructionStubs.forEach { it.close() }
    }

    /** The connection manager releases the radio on its own scope and cancels that scope last. */
    private fun awaitConnectionsEnded(mesh: BluetoothMeshService) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (mesh.connectionManager.isReusable()) {
            check(System.nanoTime() < deadline) { "the connection manager's scope is still alive" }
            Thread.onSpinWait()
        }
    }

    @Test
    fun `a mesh that never started is disposed when its identity ends`() {
        val mesh = holder.getOrCreate(app)
        mesh.startServices()
        assertTrue("Bluetooth is off, so it did not start and stays startable", mesh.isReusable())

        assertEquals(emptyList<String>(), teardown.runAll())

        assertFalse(mesh.isReusable())
        awaitConnectionsEnded(mesh)
        verify(encryption.constructed().single()).shutdown()
    }

    @Test
    fun `stopping a mesh that is not running leaves it startable`() {
        val mesh = holder.getOrCreate(app)

        mesh.stopServices()

        assertTrue(mesh.isReusable())
        assertTrue(mesh.connectionManager.isReusable())
    }

    @Test
    fun `a mesh the holder drops is disposed though it never started`() {
        val mesh = holder.getOrCreate(app)

        holder.clear()

        assertFalse(mesh.isReusable())
        awaitConnectionsEnded(mesh)
        assertNotSame(mesh, holder.getOrCreate(app))
    }

    @Test
    fun `disposing twice releases once`() {
        val mesh = holder.getOrCreate(app)

        mesh.dispose()
        mesh.dispose()

        verify(encryption.constructed().single(), times(1)).shutdown()
    }

    @Test
    fun `a running mesh that is stopped is disposed only once its leave has had its moment`() {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH,
            Manifest.permission.BLUETOOTH_ADMIN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
        shadowOf((app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter).setEnabled(true)
        val mesh = holder.getOrCreate(app)
        mesh.startServices()

        mesh.stopServices()
        // The identity ends inside that moment: the stop under way is what disposes the mesh.
        assertEquals(emptyList<String>(), teardown.runAll())
        assertTrue(mesh.isReusable())

        serviceDispatcher.scheduler.advanceTimeBy(199)
        serviceDispatcher.scheduler.runCurrent()
        assertTrue(mesh.isReusable())

        serviceDispatcher.scheduler.advanceTimeBy(1)
        serviceDispatcher.scheduler.runCurrent()
        assertFalse(mesh.isReusable())
        awaitConnectionsEnded(mesh)
        verify(encryption.constructed().single()).shutdown()
    }
}
