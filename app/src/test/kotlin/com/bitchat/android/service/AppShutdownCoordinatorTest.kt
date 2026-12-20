package com.bitchat.android.service

import android.content.Context
import android.os.Build
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.services.MessageOutboxStore
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.sync.GossipSyncManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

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
        AppShutdownCoordinator.cancelPendingShutdown()
        MessageRouter.resetForTesting()
        MessageRouter.disableSchedulerForTesting = false
        ContactDirectory.identityManagerProvider = { SecureIdentityStateManager(it) }
        MeshServiceHolder.clear()
    }

    @Test
    fun `cancelling flushPersistentStateBeforeKill rethrows CancellationException and leaves outbox scheduler running`() = runBlocking {
        val mesh = mockMesh()
        ContactDirectory.initialize(context) { mesh }
        val router = MessageRouter.getInstance(context, mesh)
        assertTrue("Expected outbox scheduler to be running", router.isSchedulerRunning)

        val gossipScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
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
                AppShutdownCoordinator.flushPersistentStateBeforeKill()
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

        router.sendPrivate("queued-before-quit", "aaaabbbbccccdddd", "peer", "msg-quit-1")

        AppShutdownCoordinator.flushPersistentStateBeforeKill()

        assertFalse("Normal shutdown must stop outbox scheduler", router.isSchedulerRunning)
        assertTrue("Outbox file must be persisted before kill", outboxFile.exists())
        val reloaded = MessageOutboxStore(outboxFile, cipher).load() as MessageOutboxStore.LoadResult.Data
        assertTrue(reloaded.entries.any { it.messageID == "msg-quit-1" })
    }

    private fun mockMesh(): MeshService {
        val mesh = mock<MeshService>()
        whenever(mesh.myPeerID).thenReturn("1111222233334444")
        whenever(mesh.getPeerNicknames()).thenReturn(emptyMap())
        whenever(mesh.getPeerInfo("aaaabbbbccccdddd")).thenReturn(null)
        whenever(mesh.hasEstablishedSession("aaaabbbbccccdddd")).thenReturn(false)
        return mesh
    }
}
