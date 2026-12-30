package com.bitchat.android.service

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.aware.WifiAwareManager
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.mesh.FragmentingPacketSender
import com.bitchat.android.mesh.MeshCore
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionManager
import com.bitchat.android.mesh.bluetooth.BluetoothConnectionManagerDelegate
import com.bitchat.android.mesh.peer.SecureAuthenticatedPeerStateStore
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.sync.GossipMessageArchive
import com.bitchat.android.sync.GossipSyncManager
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.routing.MessageRouterAccess
import com.bitchat.android.wifiaware.WifiAwareController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PanicTeardownArchiveLifecycleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val awareManager: WifiAwareManager = mock()
    private lateinit var context: Context
    private val constructionStubs = mutableListOf<MockedConstruction<*>>()
    private val syntheticPeerId = "1122334455667788"
    private val syntheticFingerprint = "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff"

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_WIFI_AWARE, true)
        shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(true)
        shadowOf(app).grantPermissions(android.Manifest.permission.NEARBY_WIFI_DEVICES)
        whenever(awareManager.isAvailable).thenReturn(true)
        context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? =
                if (name == Context.WIFI_AWARE_SERVICE) awareManager else super.getSystemService(name)
        }
        WifiAwareController.resumeAfterPanic()
        WifiAwareController.resetHotspotLeasesForTest()
        MeshServiceHolder.clear()
        GossipMessageArchive.wipeDefault(app)
    }

    @After
    fun tearDown() {
        WifiAwareController.resumeAfterPanic()
        WifiAwareController.setEnabled(false)
        WifiAwareController.resetHotspotLeasesForTest()
        MeshServiceHolder.clear()
        constructionStubs.forEach { it.close() }
        constructionStubs.clear()
        GossipMessageArchive.wipeDefault(context)
    }

    @Test
    fun `BluetoothMeshService clearAllInternalData stops synchronously without 200ms archive resurrection`() =
        runBlocking {
            var capturedBleDelegate: BluetoothConnectionManagerDelegate? = null
            constructionStubs += Mockito.mockConstruction(EncryptionService::class.java) { mock, _ ->
                whenever(mock.getIdentityFingerprint()).thenReturn(syntheticFingerprint)
                whenever(mock.signData(any())).thenReturn(ByteArray(64) { 0x5A })
            }
            constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
            constructionStubs += Mockito.mockConstruction(SecureAuthenticatedPeerStateStore::class.java)
            constructionStubs += Mockito.mockConstruction(BluetoothConnectionManager::class.java) { mock, _ ->
                whenever(mock.startServices()).thenReturn(true)
                whenever(mock.isReusable()).thenReturn(true)
                Mockito.doAnswer { invocation ->
                    val arg = invocation.getArgument<BluetoothConnectionManagerDelegate?>(0)
                    if (arg != null) capturedBleDelegate = arg
                    null
                }.whenever(mock).delegate = any()
            }

            val bluetooth = BluetoothMeshService(context)
            bluetooth.startServices()
            assertTrue(bluetooth.isReusable())
            assertNotNull(capturedBleDelegate)

            val sharedGossip = requireNotNull(MeshServiceHolder.sharedGossipSyncManager)
            sharedGossip.onPublicPacketSeen(signedBroadcastMessage("pre-panic ble public message", 1L))
            sharedGossip.persistNow()?.join()
            val defaultArchiveFile = GossipMessageArchive.defaultFile(context)
            assertTrue("default archive file must exist before panic", defaultArchiveFile.exists())

            // Trigger panic teardown: must terminate synchronously (no 200ms delay).
            bluetooth.clearAllInternalData()
            assertFalse("BluetoothMeshService must be immediately non-reusable", bluetooth.isReusable())

            MeshServiceHolder.awaitArchiveIdle()
            assertTrue(GossipMessageArchive.wipeDefault(context))
            assertFalse(defaultArchiveFile.exists())

            // Simulate a late BLE packet arriving during what used to be the 200ms teardown window.
            capturedBleDelegate?.onPacketReceived(
                packet = signedBroadcastMessage("late post-panic ble message", 2L),
                peerID = "2233445566778899",
                device = null,
                ingressLinkID = "link-1"
            )

            // Wait past the old 200ms stopServices() window and confirm no delayed persistNow()
            // re-creates public-messages.bin.
            delay(260)
            MeshServiceHolder.awaitArchiveIdle()
            assertFalse("public-messages.bin must not be resurrected after panic wipe", defaultArchiveFile.exists())
        }

    @Test
    fun `MeshServiceHolder clearForPanic wipes dirty gossip archive without stop resurrecting public-messages bin`() =
        runBlocking {
            val archiveFile = File(tempFolder.root, "public-messages.bin")
            val archive = GossipMessageArchive(archiveFile)
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            try {
                val gossip = GossipSyncManager(
                    myPeerID = syntheticPeerId,
                    scope = scope,
                    configProvider = testConfigProvider(),
                    archive = archive
                )
                MeshServiceHolder.setGossipManager(gossip) { it }
                MeshServiceHolder.startSharedGossip("BLE")
                MeshServiceHolder.startSharedGossip("WIFI")

                // Persist an initial signed public message so public-messages.bin exists on disk.
                gossip.onPublicPacketSeen(signedBroadcastMessage("first pre-panic message", 1L))
                gossip.persistNow()?.join()
                assertTrue("archive file should exist before panic", archiveFile.exists())

                // Add a second dirty (unpersisted) public message right before panic.
                gossip.onPublicPacketSeen(signedBroadcastMessage("second dirty pre-panic message", 2L))

                // Panic clear must wipe BEFORE stopping so stop()'s persistNow() never writes a Save.
                MeshServiceHolder.clearForPanic()
                MeshServiceHolder.awaitArchiveIdle()

                assertFalse("public-messages.bin must be erased after clearForPanic", archiveFile.exists())
                assertNull(MeshServiceHolder.sharedGossipSyncManager)
                assertNull(MeshServiceHolder.meshService)
                assertNull(MeshServiceHolder.unifiedMeshService)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `stopSharedGossipForPanic wipes archive before stopping when last transport detaches`() =
        runBlocking {
            val archiveFile = File(tempFolder.root, "public-messages-owners.bin")
            val archive = GossipMessageArchive(archiveFile)
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            try {
                val gossip = GossipSyncManager(
                    myPeerID = syntheticPeerId,
                    scope = scope,
                    configProvider = testConfigProvider(),
                    archive = archive
                )
                MeshServiceHolder.setGossipManager(gossip) { it }
                MeshServiceHolder.startSharedGossip("BLE")
                MeshServiceHolder.startSharedGossip("WIFI")

                gossip.onPublicPacketSeen(signedBroadcastMessage("cached pre-panic message", 1L))
                gossip.persistNow()?.join()
                assertTrue(archiveFile.exists())

                // Second dirty message arrives before panic teardown.
                gossip.onPublicPacketSeen(signedBroadcastMessage("dirty pre-panic message", 2L))

                MeshServiceHolder.stopSharedGossipForPanic("BLE")
                MeshServiceHolder.stopSharedGossipForPanic("WIFI")
                MeshServiceHolder.awaitArchiveIdle()

                assertFalse("public-messages.bin must not be resurrected on panic stop", archiveFile.exists())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `UnifiedMeshService panic teardown stops Wi-Fi Aware immediately and blocks restart until resumeAfterPanic`() {
        val constructedCores = mutableListOf<MeshCore>()
        constructionStubs += Mockito.mockConstruction(EncryptionService::class.java) { mock, _ ->
            whenever(mock.getIdentityFingerprint()).thenReturn(syntheticFingerprint)
        }
        constructionStubs += Mockito.mockConstruction(BluetoothMeshService::class.java) { mock, _ ->
            whenever(mock.myPeerID).thenReturn(syntheticPeerId)
            whenever(mock.isReusable()).thenReturn(true)
        }
        constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
        constructionStubs += Mockito.mockConstruction(MeshCore::class.java) { mock, _ ->
            constructedCores += mock
        }
        constructionStubs += Mockito.mockConstruction(FragmentingPacketSender::class.java)

        WifiAwareController.initialize(context, enabledByDefault = true)
        val prePanicWifiService = WifiAwareController.getService()
        assertNotNull(prePanicWifiService)
        assertTrue(WifiAwareController.running.value)

        val bluetooth = MeshServiceHolder.getOrCreate(context)
        val unified = MeshServiceHolder.getUnifiedOrCreate(context)

        // Panic teardown on UnifiedMeshService must stop BOTH BLE and Wi-Fi Aware immediately.
        unified.clearAllInternalData()

        assertNull("Wi-Fi Aware service must be cleared on panic", WifiAwareController.getService())
        assertFalse("Wi-Fi Aware must not report running after panic", WifiAwareController.running.value)
        assertTrue("Wi-Fi Aware must be suspended until panic wipe finishes", WifiAwareController.isSuspendedForPanic())
        verify(bluetooth, times(1)).clearAllInternalData()
        verify(constructedCores.single(), times(1)).stopForPanic()

        // Attempting to start/restart Wi-Fi Aware during panic wipe is refused.
        WifiAwareController.startIfPossible()
        WifiAwareController.restartIfStillEnabled(0L)
        assertNull(WifiAwareController.getService())
        assertFalse(WifiAwareController.running.value)

        // After panic wipe succeeds and resumeAfterPanic() runs, a brand-new service starts cleanly.
        WifiAwareController.resumeAfterPanic()
        assertFalse(WifiAwareController.isSuspendedForPanic())
        WifiAwareController.startIfPossible()
        val postPanicWifiService = WifiAwareController.getService()
        assertNotNull(postPanicWifiService)
        assertNotSame(prePanicWifiService, postPanicWifiService)
        assertTrue(WifiAwareController.running.value)
    }

    @Test
    fun `MeshServiceHolder clear tears down active Wi-Fi Aware service`() {
        constructionStubs += Mockito.mockConstruction(EncryptionService::class.java) { mock, _ ->
            whenever(mock.getIdentityFingerprint()).thenReturn(syntheticFingerprint)
        }
        constructionStubs += Mockito.mockConstruction(BluetoothMeshService::class.java) { mock, _ ->
            whenever(mock.myPeerID).thenReturn(syntheticPeerId)
            whenever(mock.isReusable()).thenReturn(true)
        }
        constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
        constructionStubs += Mockito.mockConstruction(MeshCore::class.java)
        constructionStubs += Mockito.mockConstruction(FragmentingPacketSender::class.java)

        WifiAwareController.initialize(context, enabledByDefault = true)
        assertNotNull(WifiAwareController.getService())
        assertTrue(WifiAwareController.running.value)

        MeshServiceHolder.clear()

        assertNull(WifiAwareController.getService())
        assertFalse(WifiAwareController.running.value)
    }

    @Test
    fun `concurrent WifiAwareController startIfPossible racing with clearForPanic leaves zero orphaned BluetoothMeshService`() {
        val constructedBluetooth = mutableListOf<BluetoothMeshService>()
        val constructedCores = mutableListOf<MeshCore>()
        var triggerPanicOnAwareAvailabilityCheck = false

        whenever(awareManager.isAvailable).thenAnswer {
            if (triggerPanicOnAwareAvailabilityCheck) {
                triggerPanicOnAwareAvailabilityCheck = false
                // Simulate panic firing right as WifiAwareController.startIfPossible() is mid-flight
                // (after its initial lock check, before WifiAwareMeshService instantiates).
                MeshServiceHolder.clearForPanic()
            }
            true
        }
        constructionStubs += Mockito.mockConstruction(EncryptionService::class.java) { mock, _ ->
            whenever(mock.getIdentityFingerprint()).thenReturn(syntheticFingerprint)
        }
        constructionStubs += Mockito.mockConstruction(BluetoothMeshService::class.java) { mock, _ ->
            whenever(mock.myPeerID).thenReturn(syntheticPeerId)
            whenever(mock.isReusable()).thenReturn(true)
            constructedBluetooth += mock
        }
        constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
        constructionStubs += Mockito.mockConstruction(MeshCore::class.java) { mock, _ ->
            constructedCores += mock
        }
        constructionStubs += Mockito.mockConstruction(FragmentingPacketSender::class.java)

        // Initialize disabled first, then enable with panic firing mid-startIfPossible().
        WifiAwareController.initialize(context, enabledByDefault = false)
        triggerPanicOnAwareAvailabilityCheck = true
        WifiAwareController.setEnabled(true)

        assertTrue("MeshServiceHolder must remain panic-suspended", MeshServiceHolder.isSuspendedForPanic())
        assertTrue("WifiAwareController must remain panic-suspended", WifiAwareController.isSuspendedForPanic())
        assertNull("No orphaned BluetoothMeshService may be held after panic race", MeshServiceHolder.meshService)
        assertNull("No orphaned sharedGossipSyncManager may be held after panic race", MeshServiceHolder.sharedGossipSyncManager)
        assertNull("No WifiAwareMeshService may be published after panic race", WifiAwareController.getService())
        assertFalse(WifiAwareController.running.value)
        assertTrue("No BluetoothMeshService should even be instantiated after panic set the gate", constructedBluetooth.isEmpty())

        // Interleaving 2: panic fires DURING real WifiAwareMeshService.startServices() (inside
        // awareManager.attach), AFTER WifiAwareMeshService.init already called
        // MeshServiceHolder.getOrCreateIfNotSuspended(context) and spawned BluetoothMeshService,
        // BEFORE WifiAwareController.startIfPossible() publishes the service.
        WifiAwareController.resumeAfterPanic()
        MeshServiceHolder.clear()
        var triggerPanicOnAttach = true
        Mockito.doAnswer {
            if (triggerPanicOnAttach) {
                triggerPanicOnAttach = false
                MeshServiceHolder.clearForPanic()
            }
            null
        }.whenever(awareManager).attach(any(), any())

        WifiAwareController.startIfPossible()

        assertNull("Orphaned BluetoothMeshService created mid-race must be cleared", MeshServiceHolder.meshService)
        assertNull("Orphaned shared gossip created mid-race must be cleared", MeshServiceHolder.sharedGossipSyncManager)
        assertNull("WifiAwareMeshService created mid-race must not be published", WifiAwareController.getService())
        assertFalse(WifiAwareController.running.value)
        assertTrue("Pre-panic BluetoothMeshService created mid-race must be stopped for panic", constructedBluetooth.isNotEmpty())
        verify(constructedBluetooth.last(), times(1)).stopForPanic()
        assertTrue("Pre-panic WifiAware MeshCore created mid-race must be stopped for panic", constructedCores.isNotEmpty())
        verify(constructedCores.last(), times(1)).stopForPanic()

        // Post-panic recovery (matching ChatViewModel.recreateMeshServiceAfterPanic) succeeds cleanly.
        MeshServiceHolder.clear()
        WifiAwareController.resumeAfterPanic()
        assertFalse(MeshServiceHolder.isSuspendedForPanic())
        assertFalse(WifiAwareController.isSuspendedForPanic())
        val freshBle = MeshServiceHolder.getOrCreate(context)
        assertNotNull(freshBle)
    }

    @Test
    fun `MeshServiceHolder clear preserves panic suspension and MeshForegroundService blocks start while suspended`() {
        constructionStubs += Mockito.mockConstruction(EncryptionService::class.java) { mock, _ ->
            whenever(mock.getIdentityFingerprint()).thenReturn(syntheticFingerprint)
        }
        constructionStubs += Mockito.mockConstruction(BluetoothMeshService::class.java) { mock, _ ->
            whenever(mock.myPeerID).thenReturn(syntheticPeerId)
            whenever(mock.isReusable()).thenReturn(true)
        }
        constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)

        MeshServiceHolder.clearForPanic()
        assertTrue(MeshServiceHolder.isPanicSuspended())

        // Normal ACTION_STOP / clear() must NEVER lift panic suspension.
        MeshServiceHolder.clear()
        assertTrue("MeshServiceHolder.clear() must preserve panicSuspended", MeshServiceHolder.isPanicSuspended())
        assertNull(MeshServiceHolder.getOrCreateIfNotSuspended(context))

        // MeshForegroundService.ensureMeshStarted() must refuse to recreate/start BLE while panic is suspended.
        val fgs = org.robolectric.Robolectric.buildService(MeshForegroundService::class.java).get()
        val ensureMeshStarted = MeshForegroundService::class.java.getDeclaredMethod("ensureMeshStarted").apply {
            isAccessible = true
        }
        ensureMeshStarted.invoke(fgs)
        assertNull("MeshForegroundService must not start BLE while panicSuspended", MeshServiceHolder.meshService)
        assertNull("MeshForegroundService must not create UnifiedMeshService while panicSuspended", MeshServiceHolder.unifiedMeshService)

        // Only explicit resumeAfterPanic() lifts panic suspension.
        MeshServiceHolder.resumeAfterPanic()
        assertFalse(MeshServiceHolder.isPanicSuspended())
        assertNotNull(MeshServiceHolder.getOrCreateIfNotSuspended(context))
    }

    @Test
    fun `WifiAwareController ABA panic-and-resume race destroys stale pre-panic service without clobbering post-panic services`() {
        val constructedCores = mutableListOf<MeshCore>()
        val constructedBluetooth = mutableListOf<BluetoothMeshService>()
        constructionStubs += Mockito.mockConstruction(EncryptionService::class.java) { mock, _ ->
            whenever(mock.getIdentityFingerprint()).thenReturn(syntheticFingerprint)
        }
        constructionStubs += Mockito.mockConstruction(BluetoothMeshService::class.java) { mock, _ ->
            whenever(mock.myPeerID).thenReturn(syntheticPeerId)
            whenever(mock.isReusable()).thenReturn(true)
            constructedBluetooth += mock
        }
        constructionStubs += Mockito.mockConstruction(NotificationManager::class.java)
        constructionStubs += Mockito.mockConstruction(MeshCore::class.java) { mock, _ ->
            constructedCores += mock
        }
        constructionStubs += Mockito.mockConstruction(FragmentingPacketSender::class.java)

        WifiAwareController.initialize(context, enabledByDefault = false)
        var postPanicBle: BluetoothMeshService? = null
        var postPanicGossip: GossipSyncManager? = null
        val postPanicScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        var triggerFullPanicAndResume = true
        try {
            Mockito.doAnswer {
                if (triggerFullPanicAndResume) {
                    triggerFullPanicAndResume = false
                    // Simulate full ABA: panic triggers AND completes resumeAfterPanic(),
                    // recreating fresh post-panic BLE + shared gossip BEFORE startIfPossible()
                    // reaches its publish lock.
                    MeshServiceHolder.clearForPanic()
                    WifiAwareController.resumeAfterPanic()
                    postPanicBle = MeshServiceHolder.getOrCreate(context)
                    val gossip = GossipSyncManager(
                        myPeerID = syntheticPeerId,
                        scope = postPanicScope,
                        configProvider = testConfigProvider()
                    )
                    MeshServiceHolder.setGossipManager(gossip) { it }
                    postPanicGossip = gossip
                }
                null
            }.whenever(awareManager).attach(any(), any())

            WifiAwareController.setEnabled(true)

            // 1. Stale pre-panic WifiAwareMeshService must NOT be published and MUST be torn down via stopForPanic().
            assertNull("Stale pre-panic WifiAwareMeshService must not be published after ABA", WifiAwareController.getService())
            assertFalse(WifiAwareController.running.value)
            verify(constructedCores.first(), times(1)).stopForPanic()

            // 2. Fresh post-panic services created after resumeAfterPanic() must remain completely intact!
            assertFalse("Post-panic MeshServiceHolder must not be re-suspended", MeshServiceHolder.isPanicSuspended())
            assertFalse("Post-panic WifiAwareController must not be re-suspended", WifiAwareController.isSuspendedForPanic())
            assertSame("Fresh post-panic BluetoothMeshService must not be clobbered", postPanicBle, MeshServiceHolder.meshService)
            assertSame("Fresh post-panic shared gossip must not be clobbered", postPanicGossip, MeshServiceHolder.sharedGossipSyncManager)

            // 3. A stale expectedGeneration passed to MeshServiceHolder.clearForPanic must also be a no-op.
            val staleGen = MeshServiceHolder.currentPanicGeneration() - 1L
            MeshServiceHolder.clearForPanic(expectedGeneration = staleGen)
            assertFalse(MeshServiceHolder.isPanicSuspended())
            assertSame(postPanicBle, MeshServiceHolder.meshService)
            assertSame(postPanicGossip, MeshServiceHolder.sharedGossipSyncManager)
        } finally {
            postPanicScope.cancel()
        }
    }

    @Test
    fun `AppShutdownCoordinator flushes dirty recent gossip archive before process kill`() =
        runBlocking {
            val archiveFile = File(tempFolder.root, "clean-quit-archive.bin")
            val archive = GossipMessageArchive(archiveFile)
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            try {
                val gossip = GossipSyncManager(
                    myPeerID = syntheticPeerId,
                    scope = scope,
                    configProvider = testConfigProvider(),
                    archive = archive
                )
                MeshServiceHolder.setGossipManager(gossip) { it }
                MeshServiceHolder.startSharedGossip("BLE")

                // Recent <60s message that has NOT yet been flushed by periodic cleanupJob.
                gossip.onPublicPacketSeen(signedBroadcastMessage("recent-before-quit", 1L))
                assertFalse("Archive should not yet be written before shutdown flush", archiveFile.exists())

                AppShutdownCoordinator.flushPersistentStateBeforeKill(MessageRouterAccess(context))

                assertTrue("Clean-quit flush must persist dirty archive before Process.killProcess", archiveFile.exists())
                val restored = archive.load()
                assertTrue(restored.any { String(it.payload) == "recent-before-quit" })
            } finally {
                scope.cancel()
            }
        }

    private fun testConfigProvider(): GossipSyncManager.ConfigProvider =
        object : GossipSyncManager.ConfigProvider {
            override fun seenCapacity(): Int = 100
            override fun gcsMaxBytes(): Int = 400
            override fun gcsTargetFpr(): Double = 0.01
        }

    private fun signedBroadcastMessage(content: String, seq: Long): BitchatPacket =
        BitchatPacket(
            version = 1u,
            type = MessageType.MESSAGE.value,
            senderID = ByteArray(8) { (it + 1).toByte() },
            recipientID = SpecialRecipients.BROADCAST,
            timestamp = (System.currentTimeMillis() + seq).toULong(),
            payload = content.toByteArray(Charsets.UTF_8),
            signature = ByteArray(64) { (seq + it).toByte() },
            ttl = 7u
        )
}
