package com.bitchat.android.service

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.services.routing.MessageOutboxStore
import com.bitchat.android.services.routing.MessageRouter
import com.bitchat.android.services.routing.MessageRouterAccess
import com.bitchat.android.sync.GossipSyncManager
import dagger.Lazy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class AppShutdownCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var outboxFile: File
    private lateinit var cipher: InMemoryConversationStorageCipher

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        MeshServiceHolder.clear()
        val prefs = context.getSharedPreferences(
            "shutdown-test-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(prefs, testOnly = true) }

        outboxFile = File(tempFolder.root, "message_outbox/outbox.sealed")
        cipher = InMemoryConversationStorageCipher()

        MessageRouter.disableSchedulerForTesting = false
        MessageRouter.resetForTesting()
        MessageRouter.outboxStoreFactory = { MessageOutboxStore(outboxFile, cipher) }
    }

    @After
    fun tearDown() {
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(it) }
        MeshServiceHolder.clear()
    }

    @Test
    fun `reopenAfterShutdown returns false when no shutdown is in progress`() = runTest {
        val coordinator = createCoordinator(
            scope = backgroundScope,
            awaitConversations = {},
            torApplyMode = {},
            restarter = {},
            killProcess = {}
        )
        assertFalse(coordinator.reopenAfterShutdown())
    }

    @Test
    fun `quit flushes conversations, stops services, and kills process`() = runTest {
        val app = mock<Application>()
        whenever(app.packageName).thenReturn("com.bitchat.droid")
        val mesh = mock<MeshService>()
        val notifications = mock<NotificationManagerCompat>()
        var stoppedFg = 0
        var stoppedSvc = 0
        var killed = 0
        var restarted = 0

        val coordinator = createCoordinator(
            scope = backgroundScope,
            awaitConversations = {},
            torApplyMode = {},
            restarter = { restarted++ },
            killProcess = { killed++ }
        )

        coordinator.requestFullShutdownAndKill(
            app = app,
            mesh = mesh,
            notificationManager = notifications,
            stopForeground = { stoppedFg++ },
            stopService = { stoppedSvc++ }
        )
        // Second call while shutting down is ignored.
        coordinator.requestFullShutdownAndKill(
            app = app,
            mesh = mesh,
            notificationManager = notifications,
            stopForeground = { stoppedFg++ },
            stopService = { stoppedSvc++ }
        )
        runCurrent()
        advanceTimeBy(5_500)
        runCurrent()

        assertEquals(1, stoppedFg)
        assertEquals(1, stoppedSvc)
        assertEquals(1, killed)
        assertEquals(0, restarted)
        verify(mesh, times(1)).stopServices()
    }

    @Test
    fun `reopen during quit skips slow tor stop and restarts process after conversation flush`() = runTest {
        val app = mock<Application>()
        whenever(app.packageName).thenReturn("com.bitchat.droid")
        val mesh = mock<MeshService>()
        val notifications = mock<NotificationManagerCompat>()
        val conversationFlushGate = CompletableDeferred<Unit>()
        val torStopNeverCompletes = CompletableDeferred<Unit>()
        var killed = 0
        var restartFlag: Boolean? = null

        val coordinator = createCoordinator(
            scope = backgroundScope,
            awaitConversations = { conversationFlushGate.await() },
            torApplyMode = { torStopNeverCompletes.await() },
            restarter = { reopenOnlyIfInFront -> restartFlag = reopenOnlyIfInFront },
            killProcess = { killed++ }
        )

        coordinator.requestFullShutdownAndKill(
            app = app,
            mesh = mesh,
            notificationManager = notifications,
            stopForeground = {},
            stopService = {}
        )
        runCurrent()

        assertTrue(coordinator.reopenAfterShutdown())
        runCurrent()
        // Must still wait for conversation flush before restarting.
        assertEquals(null, restartFlag)

        conversationFlushGate.complete(Unit)
        advanceTimeBy(200)
        runCurrent()

        // Restarted without waiting 5s for Tor!
        assertEquals(false, restartFlag)
        assertEquals(0, killed)
    }

    @Test
    fun `cancelling flushPersistentStateBeforeKill rethrows CancellationException and leaves outbox scheduler running`() = runBlocking {
        val mesh = mockMesh()
        ContactDirectory.initialize(context) { mesh }
        val router = MessageRouter.getInstance(context, mesh)
        assertTrue("Expected outbox scheduler to be running", router.isSchedulerRunning)

        val gossipScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val coordinator = createCoordinator(
            scope = gossipScope,
            awaitConversations = {},
            torApplyMode = {},
            restarter = {},
            killProcess = {}
        )
        val archiveAwaitEntered = CompletableDeferred<Unit>()
        val blocker = CompletableDeferred<Unit>()
        try {
            val gossip = GossipSyncManager(
                myPeerID = "1111222233334444",
                scope = gossipScope,
                configProvider = object : GossipSyncManager.ConfigProvider {
                    override fun seenCapacity(): Int = 100
                    override fun gcsMaxBytes(): Int = 1024
                    override fun gcsTargetFpr(): Double = 0.01
                }
            )
            gossip.setArchivePrerequisite {
                archiveAwaitEntered.complete(Unit)
                blocker.await()
            }
            MeshServiceHolder.setGossipManager(gossip) { it }

            val job = launch {
                AppShutdownCoordinator.flushPersistentStateBeforeKill(MessageRouterAccess(context))
            }

            withTimeout(2_000L) {
                archiveAwaitEntered.await()
            }
            job.cancel()
            withTimeout(2_000L) {
                job.join()
            }

            assertTrue("Cancelled flush job must complete as cancelled", job.isCancelled)
            assertTrue(
                "Cancelling pending shutdown must NOT fall through to router.stopOutboxScheduler()",
                router.isSchedulerRunning
            )
        } finally {
            blocker.complete(Unit)
            gossipScope.cancel()
        }
    }

    @Test
    fun `normal flushPersistentStateBeforeKill stops outbox scheduler and flushes outbox to disk`() = runBlocking {
        val mesh = mockMesh()
        ContactDirectory.initialize(context) { mesh }
        val router = MessageRouter.getInstance(context, mesh)
        assertTrue(router.isSchedulerRunning)

        val coordinatorScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            val coordinator = createCoordinator(
                scope = coordinatorScope,
                awaitConversations = {},
                torApplyMode = {},
                restarter = {},
                killProcess = {}
            )

            router.sendPrivate("queued-before-quit", "aaaabbbbccccdddd", "peer", "msg-quit-1")

            AppShutdownCoordinator.flushPersistentStateBeforeKill(MessageRouterAccess(context))

            assertFalse("Normal shutdown must stop outbox scheduler", router.isSchedulerRunning)
            assertTrue("Outbox file must be persisted before kill", outboxFile.exists())
            val reloaded = MessageOutboxStore(outboxFile, cipher).load() as MessageOutboxStore.LoadResult.Data
            assertTrue(reloaded.entries.any { it.messageID == "msg-quit-1" })
        } finally {
            coordinatorScope.cancel()
        }
    }

    private fun mockMesh(): MeshService {
        val mesh = mock<MeshService>()
        whenever(mesh.myPeerID).thenReturn("1111222233334444")
        whenever(mesh.getPeerNicknames()).thenReturn(emptyMap())
        whenever(mesh.getPeerInfo("aaaabbbbccccdddd")).thenReturn(null)
        whenever(mesh.hasEstablishedSession("aaaabbbbccccdddd")).thenReturn(false)
        return mesh
    }

    private fun createCoordinator(
        scope: CoroutineScope,
        awaitConversations: suspend () -> Unit,
        torApplyMode: suspend () -> Unit,
        restarter: (Boolean) -> Unit,
        killProcess: () -> Unit
    ): AppShutdownCoordinator {
        val relayManager = mock<NostrRelayManager>()
        val powerManager = mock<PowerManager>()
        return AppShutdownCoordinator(
            relayManager = Lazy { relayManager },
            powerManager = Lazy { powerManager },
            restarter = Lazy { ProcessRestarter(restarter) },
            stopTor = { torApplyMode() },
            awaitConversations = awaitConversations,
            clearAppState = {},
            scope = scope,
            killProcess = killProcess
        )
    }
}
