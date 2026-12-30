package com.bitchat.android.chat.media

import com.bitchat.android.R
import com.bitchat.android.chat.AttachmentKind
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.attachmentChat
import com.bitchat.android.chat.notice
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ConversationRepository
import com.bitchat.android.conversations.InMemoryConversationStorageCipher
import com.bitchat.android.features.media.remote.InternetMediaSender
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PreparedPrivateMediaTransfer
import com.bitchat.android.mesh.PrivateMediaPreparation
import com.bitchat.android.mesh.PrivateMediaRejection
import com.bitchat.android.mesh.PrivateMediaWireMode
import com.bitchat.android.mesh.TransferProgressEvent
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.PeerInfo
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaSendingManagerMigrationTest {
    private val peerID = "8877665544332211"
    private val group = GroupIds.peerID(ByteArray(16) { 7 })
    private lateinit var state: ChatState
    private lateinit var mesh: MeshService
    private lateinit var channelManager: ChannelManager
    private val internetMedia = mock<InternetMediaSender>()
    private lateinit var manager: MediaSendingManager
    private lateinit var file: File
    private lateinit var conversationRepository: ConversationRepository
    private lateinit var conversationDatabaseName: String

    @Before
    fun setup() {
        state = ChatState(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        state.setNickname("me")
        conversationDatabaseName = "media-send-${UUID.randomUUID()}.db"
        conversationRepository = ConversationRepository(
            context = org.robolectric.RuntimeEnvironment.getApplication(),
            dispatcher = Dispatchers.Unconfined,
            databaseName = conversationDatabaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(conversationRepository)
        mesh = mock()
        whenever(mesh.myPeerID).thenReturn("0011223344556677")
        whenever(mesh.getPeerNicknames()).thenReturn(mapOf(peerID to "old peer"))
        channelManager = mock()
        manager = MediaSendingManager(
            state,
            MessageManager(state),
            channelManager,
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            internetMedia = internetMedia,
            mediaWorkDispatcher = Dispatchers.Unconfined,
            getString = { id -> EnglishStrings.get(id) },
            getMeshService = { mesh }
        )
        file = kotlin.io.path.createTempFile("private-media", ".jpg").toFile().apply {
            writeBytes(ByteArray(128) { it.toByte() })
        }
    }

    @After
    fun tearDown() {
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(null)
        conversationRepository.closeForTest()
        org.robolectric.RuntimeEnvironment.getApplication()
            .deleteDatabase(conversationDatabaseName)
        file.delete()
    }

    @Test
    fun `preflight rejection creates only a visible failure and no file echo or send`() {
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.Rejected("too many fragments", PrivateMediaRejection.TOO_LARGE))

        manager.sendImageNote(peerID, null, file.absolutePath)

        val messages = state.privateChats.value[peerID].orEmpty()
        assertEquals(1, messages.size)
        assertEquals(text(R.string.media_error_too_large_nearby), messages.single().content)
        assertTrue(messages.none { it.type == com.bitchat.android.model.BitchatMessageType.Image })
        assertEquals(null, manager.legacyPrivateMediaConsent.value)
        verify(mesh, never()).sendFilePrivate(any(), any())
    }

    @Test
    fun `private preparation runs on the configured media worker`() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "private-media-test-worker")
        }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            val preparationThread = AtomicReference<String>()
            val prepared = CountDownLatch(1)
            whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
                .thenAnswer {
                    preparationThread.set(Thread.currentThread().name)
                    prepared.countDown()
                    PrivateMediaPreparation.Rejected("test complete")
                }
            val asynchronousManager = MediaSendingManager(
                state,
                MessageManager(state),
                mock(),
                CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                internetMedia = mock(),
                mediaWorkDispatcher = dispatcher,
                getString = { id -> EnglishStrings.get(id) },
                getMeshService = { mesh }
            )

            asynchronousManager.sendImageNote(peerID, null, file.absolutePath)

            assertTrue(prepared.await(5, TimeUnit.SECONDS))
            assertTrue(preparationThread.get().contains("private-media-test-worker"))
        } finally {
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `video is offered only where the mesh can carry it`() {
        val connected = mock<PeerInfo>()
        whenever(connected.isConnected).thenReturn(true)

        assertTrue(manager.canSendVideo(null))
        assertEquals(false, manager.canSendVideo(peerID))
        whenever(mesh.getPeerInfo(peerID)).thenReturn(connected)
        assertTrue(manager.canSendVideo(peerID))
        assertEquals(false, manager.canSendVideo(group))
    }

    @Test
    fun `pinned downgrade rejection is visible without a file echo or send`() {
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(
                PrivateMediaPreparation.Rejected("pinned", PrivateMediaRejection.NOT_ENCRYPTABLE)
            )

        manager.sendImageNote(peerID, null, file.absolutePath)

        val messages = state.privateChats.value[peerID].orEmpty()
        assertEquals(1, messages.size)
        assertTrue(messages.single().content == text(R.string.media_error_not_encrypted))
        assertTrue(messages.none { it.type == com.bitchat.android.model.BitchatMessageType.Image })
        verify(mesh, never()).sendFilePrivate(any(), any())
    }

    @Test
    fun `missing Noise session retains first send and commits after proof resolution`() {
        val commits = AtomicInteger(0)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)
            .thenAnswer { invocation ->
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = invocation.getArgument<String>(2),
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = null
                    ) {
                        commits.incrementAndGet()
                        true
                    }
                )
            }

        manager.sendImageNote(peerID, null, file.absolutePath)

        verify(mesh, times(1)).initiateNoiseHandshake(peerID)
        assertTrue(state.privateChats.value[peerID].isNullOrEmpty())
        assertEquals(null, manager.legacyPrivateMediaConsent.value)

        manager.retryPendingPrivateMedia(peerID)

        assertEquals(1, commits.get())
        assertEquals(1, state.privateChats.value[peerID]?.size)
        verify(mesh, times(2)).prepareFilePrivate(eq(peerID), any(), any(), eq(false))
        verify(mesh, never()).sendFilePrivate(any(), any())
    }

    @Test
    fun `a sent private photo is named like iOS and stored under the transfer's shared ID`() {
        val sharedID = "media-00112233445566778899aabbccddeeff"
        val sentNames = mutableListOf<String>()
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenAnswer { invocation ->
                sentNames += invocation.getArgument<com.bitchat.android.model.BitchatFilePacket>(1).fileName
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = invocation.getArgument(2),
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = sharedID
                    ) { true }
                )
            }

        manager.sendImageNote(peerID, null, file.absolutePath)

        assertEquals(listOf(sharedID), state.privateChats.value[peerID].orEmpty().map { it.id })
        assertTrue(
            sentNames.single(),
            Regex("img_\\d{8}_\\d{6}_[0-9A-F]{8}(-[0-9A-F]{4}){3}-[0-9A-F]{12}\\.jpg").matches(sentNames.single())
        )
    }

    @Test
    fun `contact conversation resolves to live mesh peer for voice image and file sends`() {
        val noisePublicKey = ByteArray(32) { (it + 1).toByte() }
        val conversationID =
            ContactIdentityResolver.contactConversationIdForNoiseKey(noisePublicKey)
        whenever(mesh.getPeerInfo(peerID)).thenReturn(
            PeerInfo(
                id = peerID,
                nickname = "old peer",
                isConnected = true,
                isDirectConnection = true,
                noisePublicKey = noisePublicKey,
                signingPublicKey = null,
                isVerifiedNickname = true,
                lastSeen = System.currentTimeMillis()
            )
        )
        val commits = AtomicInteger(0)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenAnswer { invocation ->
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = invocation.getArgument(2),
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = null
                    ) {
                        commits.incrementAndGet()
                        true
                    }
                )
            }
        val genericFile = kotlin.io.path.createTempFile("private-media", ".txt").toFile().apply {
            writeText("private attachment")
        }
        try {
            manager.sendVoiceNote(conversationID, null, file.absolutePath)
            manager.sendImageNote(conversationID, null, file.absolutePath)
            manager.sendFileNote(conversationID, null, genericFile.absolutePath)

            assertEquals(3, commits.get())
            assertEquals(
                listOf(BitchatMessageType.Audio, BitchatMessageType.Image, BitchatMessageType.File),
                state.privateChats.value[conversationID].orEmpty().map { it.type }
            )
            verify(mesh, times(3))
                .prepareFilePrivate(eq(peerID), any(), any(), eq(false))
            verify(mesh, never())
                .prepareFilePrivate(eq(conversationID), any(), any(), any())
        } finally {
            genericFile.delete()
        }
    }

    @Test
    fun `mesh policy callback retries contact conversation using live peer ID`() {
        val noisePublicKey = ByteArray(32) { (it + 1).toByte() }
        val conversationID =
            ContactIdentityResolver.contactConversationIdForNoiseKey(noisePublicKey)
        whenever(mesh.getPeerInfo(peerID)).thenReturn(
            PeerInfo(
                id = peerID,
                nickname = "old peer",
                isConnected = true,
                isDirectConnection = true,
                noisePublicKey = noisePublicKey,
                signingPublicKey = null,
                isVerifiedNickname = true,
                lastSeen = System.currentTimeMillis()
            )
        )
        val commits = AtomicInteger(0)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)
            .thenAnswer { invocation ->
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = invocation.getArgument(2),
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = null
                    ) {
                        commits.incrementAndGet()
                        true
                    }
                )
            }

        manager.sendVoiceNote(conversationID, null, file.absolutePath)
        manager.retryPendingPrivateMedia(peerID)

        assertEquals(1, commits.get())
        assertEquals(BitchatMessageType.Audio, state.privateChats.value[conversationID]?.single()?.type)
        verify(mesh).initiateNoiseHandshake(peerID)
        verify(mesh, never()).initiateNoiseHandshake(conversationID)
    }

    @Test
    fun `awaiting peer state retains send and watchdog resolution offers legacy consent`() {
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.AwaitingPeerState)
            .thenReturn(PrivateMediaPreparation.RequiresLegacyConsent("relay-visible warning"))

        manager.sendImageNote(peerID, null, file.absolutePath)

        verify(mesh, never()).initiateNoiseHandshake(peerID)
        assertTrue(state.privateChats.value[peerID].isNullOrEmpty())
        assertEquals(null, manager.legacyPrivateMediaConsent.value)

        manager.retryPendingPrivateMedia(peerID)

        assertNotNull(manager.legacyPrivateMediaConsent.value)
        assertTrue(state.privateChats.value[peerID].isNullOrEmpty())
    }

    @Test
    fun `reentrant proof resolution during preparation cannot lose first send intent`() {
        val commits = AtomicInteger(0)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenAnswer {
                manager.retryPendingPrivateMedia(peerID)
                PrivateMediaPreparation.AwaitingPeerState
            }
            .thenAnswer { invocation ->
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = invocation.getArgument<String>(2),
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = null
                    ) {
                        commits.incrementAndGet()
                        true
                    }
                )
            }

        manager.sendImageNote(peerID, null, file.absolutePath)

        assertEquals(1, commits.get())
        assertEquals(1, state.privateChats.value[peerID]?.size)
        verify(mesh, times(2)).prepareFilePrivate(eq(peerID), any(), any(), eq(false))
    }

    @Test
    fun `legacy consent is one shot rechecks policy and echoes only after approval`() {
        val commits = AtomicInteger(0)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.RequiresLegacyConsent("relay-visible warning"))
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(true)))
            .thenAnswer { invocation ->
                val transferId = invocation.getArgument<String>(2)
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = transferId,
                        // Simulate the capability becoming authenticated while
                        // the consent dialog was open: recheck must upgrade.
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = null
                    ) {
                        commits.incrementAndGet()
                        true
                    }
                )
            }

        manager.sendImageNote(peerID, null, file.absolutePath)

        assertTrue(state.privateChats.value[peerID].isNullOrEmpty())
        val request = manager.legacyPrivateMediaConsent.value
        assertNotNull(request)

        manager.approveLegacyPrivateMedia(request!!.requestId)
        manager.approveLegacyPrivateMedia(request.requestId)

        assertEquals(1, commits.get())
        assertEquals(1, state.privateChats.value[peerID]?.size)
        assertEquals(null, manager.legacyPrivateMediaConsent.value)
        verify(mesh, times(1)).prepareFilePrivate(eq(peerID), any(), any(), eq(false))
        verify(mesh, times(1)).prepareFilePrivate(eq(peerID), any(), any(), eq(true))
    }

    @Test
    fun `prepared transfer ID mismatch aborts before local echo or commit`() {
        val commits = AtomicInteger(0)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = "wrong-transfer-id",
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = null
                    ) {
                        commits.incrementAndGet()
                        true
                    }
                )
            )

        manager.sendImageNote(peerID, null, file.absolutePath)

        assertEquals(0, commits.get())
        assertTrue(state.privateChats.value[peerID].isNullOrEmpty())
    }

    @Test
    fun `failed prepared commit keeps a retryable failed local file echo`() {
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenAnswer { invocation ->
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = invocation.getArgument(2),
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = null
                    ) {
                        false
                    }
                )
            }

        manager.sendImageNote(peerID, null, file.absolutePath)

        val messages = state.privateChats.value[peerID].orEmpty()
        assertEquals(2, messages.size)
        val fileEcho = messages.single { it.type == BitchatMessageType.Image }
        assertTrue(fileEcho.deliveryStatus is DeliveryStatus.Failed)
        assertEquals(text(R.string.media_not_sent), messages.single { it.isAppNotice }.content)
    }

    @Test
    fun `oversized file failure is posted to the private conversation and nothing is sent`() {
        val bigFile = kotlin.io.path.createTempFile("oversized-private", ".jpg").toFile()
        try {
            bigFile.writeBytes(ByteArray(11 * 1024 * 1024) { 0x42 })

            manager.sendImageNote(peerID, null, bigFile.absolutePath)

            val messages = state.privateChats.value[peerID].orEmpty()
            assertEquals(1, messages.size)
            assertTrue(messages.single().content.contains("too large"))
            assertTrue(messages.none { it.type == com.bitchat.android.model.BitchatMessageType.Image })
            assertTrue(state.getMessagesValue().none { it.content.contains("too large") })
            verify(mesh, never()).prepareFilePrivate(any(), any(), any(), any())
        } finally {
            bigFile.delete()
        }
    }

    @Test
    fun `oversized file failure is posted to the channel and nothing is sent`() {
        val bigFile = kotlin.io.path.createTempFile("oversized-channel", ".jpg").toFile()
        try {
            bigFile.writeBytes(ByteArray(11 * 1024 * 1024) { 0x42 })

            manager.sendImageNote(null, "#test", bigFile.absolutePath)

            val channelMessages = state.getChannelMessagesValue()["#test"].orEmpty()
            assertEquals(1, channelMessages.size)
            assertTrue(channelMessages.single().content.contains("too large"))
            assertTrue(state.getMessagesValue().none { it.content.contains("too large") })
            verify(mesh, never()).prepareFilePrivate(any(), any(), any(), any())
        } finally {
            bigFile.delete()
        }
    }

    @Test
    fun `cancelled consent cannot later send or echo`() {
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.RequiresLegacyConsent("relay-visible warning"))

        manager.sendImageNote(peerID, null, file.absolutePath)
        val request = manager.legacyPrivateMediaConsent.value!!
        manager.cancelLegacyPrivateMedia(request.requestId)
        manager.approveLegacyPrivateMedia(request.requestId)

        assertTrue(state.privateChats.value[peerID].isNullOrEmpty())
        verify(mesh, never()).prepareFilePrivate(eq(peerID), any(), any(), eq(true))
    }

    @Test
    fun `contact away from the mesh gets voice notes and photos over the internet`() {
        whenever(internetMedia.canReach(peerID)).thenReturn(true)

        manager.sendVoiceNote(peerID, null, file.absolutePath)
        manager.sendImageNote(peerID, null, file.absolutePath)

        val messages = state.privateChats.value[peerID].orEmpty()
        assertEquals(
            listOf(BitchatMessageType.Audio, BitchatMessageType.Image),
            messages.map { it.type }
        )
        messages.forEach { message ->
            assertEquals(file.absolutePath, message.content)
            assertEquals(DeliveryStatus.PartiallyDelivered(0, 100), message.deliveryStatus)
            assertEquals(message.id, message.wireMessageID)
            verify(internetMedia).send(eq(peerID), any(), eq(message.id), any())
        }
        verify(mesh, never()).prepareFilePrivate(any(), any(), any(), any())
    }

    @Test
    fun `a group gets photos and voice notes over the internet`() {
        whenever(internetMedia.canReach(group)).thenReturn(true)

        manager.sendVoiceNote(group, null, file.absolutePath)
        manager.sendImageNote(group, null, file.absolutePath)

        val messages = state.privateChats.value[group].orEmpty()
        assertEquals(
            listOf(BitchatMessageType.Audio, BitchatMessageType.Image),
            messages.map { it.type }
        )
        messages.forEach { message ->
            assertEquals(message.id, message.wireMessageID)
            verify(internetMedia).send(eq(group), any(), eq(message.id), any())
        }
        verify(mesh, never()).prepareFilePrivate(any(), any(), any(), any())
    }

    @Test
    fun `what was said into a group we left is deleted`() {
        manager.sendVoiceNote(group, null, file.absolutePath)

        assertTrue(state.privateChats.value[group].isNullOrEmpty())
        assertTrue(!file.exists())
        verify(internetMedia, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `nearby contact gets media over the mesh even if the internet would work`() {
        whenever(internetMedia.canReach(peerID)).thenReturn(true)
        peerIsConnected(true)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.Rejected("too many fragments", PrivateMediaRejection.TOO_LARGE))

        manager.sendImageNote(peerID, null, file.absolutePath)

        verify(mesh).prepareFilePrivate(eq(peerID), any(), any(), eq(false))
        verify(internetMedia, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `media moves to the internet when the contact leaves before the mesh send starts`() {
        whenever(internetMedia.canReach(peerID)).thenReturn(true)
        peerIsConnected(true)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenAnswer {
                peerIsConnected(false)
                PrivateMediaPreparation.Rejected("peer left")
            }

        manager.sendImageNote(peerID, null, file.absolutePath)

        val message = state.privateChats.value[peerID].orEmpty().single()
        verify(internetMedia).send(eq(peerID), any(), eq(message.id), any())
    }

    @Test
    fun `media moves to the internet when the secure session times out after the contact left`() {
        val scheduler = TestCoroutineScheduler()
        val manager = managerWithVirtualTime(scheduler)
        whenever(internetMedia.canReach(peerID)).thenReturn(true)
        peerIsConnected(true)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)

        manager.sendImageNote(peerID, null, file.absolutePath)
        verify(internetMedia, never()).send(any(), any(), any(), any())

        peerIsConnected(false)
        scheduler.advanceTimeBy(MediaSendingManager.PENDING_PRIVATE_MEDIA_TIMEOUT_MS + 1)

        val message = state.privateChats.value[peerID].orEmpty().single()
        assertEquals(BitchatMessageType.Image, message.type)
        verify(internetMedia).send(eq(peerID), any(), eq(message.id), any())
    }

    @Test
    fun `secure session timeout while the contact is still nearby stays on the mesh`() {
        val scheduler = TestCoroutineScheduler()
        val manager = managerWithVirtualTime(scheduler)
        whenever(internetMedia.canReach(peerID)).thenReturn(true)
        peerIsConnected(true)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)

        manager.sendImageNote(peerID, null, file.absolutePath)
        scheduler.advanceTimeBy(MediaSendingManager.PENDING_PRIVATE_MEDIA_TIMEOUT_MS + 1)

        val notice = state.privateChats.value[peerID].orEmpty().single()
        assertTrue(notice.isAppNotice)
        assertEquals(text(R.string.media_not_sent), notice.content)
        verify(internetMedia, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `a photo whose connection timed out waits above the field again`() {
        val scheduler = TestCoroutineScheduler()
        val manager = managerWithVirtualTime(scheduler)
        peerIsConnected(true)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)
        val photo = ComposerAttachment(file.absolutePath, AttachmentKind.Photo)
        manager.attach(peerID, null, photo)

        manager.sendAttachment(peerID, null) {}
        assertTrue(manager.attachments.value.isEmpty())
        scheduler.advanceTimeBy(MediaSendingManager.PENDING_PRIVATE_MEDIA_TIMEOUT_MS + 1)

        assertEquals(mapOf(attachmentChat(peerID, null) to photo), manager.attachments.value)
        assertTrue(file.exists())
    }

    @Test
    fun `a photo that timed out does not replace one chosen meanwhile`() {
        val scheduler = TestCoroutineScheduler()
        val manager = managerWithVirtualTime(scheduler)
        peerIsConnected(true)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)
        manager.attach(peerID, null, ComposerAttachment(file.absolutePath, AttachmentKind.Photo))
        manager.sendAttachment(peerID, null) {}
        val chosenMeanwhile = ComposerAttachment("other.jpg", AttachmentKind.Photo)
        manager.attach(peerID, null, chosenMeanwhile)

        scheduler.advanceTimeBy(MediaSendingManager.PENDING_PRIVATE_MEDIA_TIMEOUT_MS + 1)

        assertEquals(listOf(chosenMeanwhile), manager.attachments.value.values.toList())
        assertTrue(!file.exists())
    }

    @Test
    fun `a photo that was rejected or declined waits above the field again`() {
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.Rejected("no transport"))
            .thenReturn(PrivateMediaPreparation.RequiresLegacyConsent("relay-visible warning"))
        val photo = ComposerAttachment(file.absolutePath, AttachmentKind.Photo)
        val waiting = mapOf(attachmentChat(peerID, null) to photo)
        manager.attach(peerID, null, photo)

        manager.sendAttachment(peerID, null) {}
        assertEquals(waiting, manager.attachments.value)

        manager.sendAttachment(peerID, null) {}
        assertTrue(manager.attachments.value.isEmpty())
        manager.cancelLegacyPrivateMedia(manager.legacyPrivateMediaConsent.value!!.requestId)
        assertEquals(waiting, manager.attachments.value)
        assertTrue(file.exists())
    }

    @Test
    fun `file the internet route refuses is explained and not echoed`() {
        whenever(internetMedia.canReach(peerID)).thenReturn(true)
        whenever(internetMedia.rejectionReason(any())).thenReturn("unsupported")

        manager.sendFileNote(peerID, null, file.absolutePath)

        val message = state.privateChats.value[peerID].orEmpty().single()
        assertTrue(message.isAppNotice)
        assertTrue(message.content.contains("unsupported"))
        verify(internetMedia, never()).send(any(), any(), any(), any())
    }

    @Test
    fun `cancelling an internet send removes the message only if it was stopped in time`() {
        whenever(internetMedia.canReach(peerID)).thenReturn(true)
        manager.sendImageNote(peerID, null, file.absolutePath)
        val messageID = state.privateChats.value[peerID].orEmpty().single().id

        whenever(internetMedia.cancel(messageID)).thenReturn(false)
        manager.cancelMediaSend(messageID)
        assertEquals(1, state.privateChats.value[peerID].orEmpty().size)

        whenever(internetMedia.cancel(messageID)).thenReturn(true)
        manager.cancelMediaSend(messageID)
        assertTrue(state.privateChats.value[peerID].isNullOrEmpty())
    }

    @Test
    fun `retrying over the internet sends the same message once more, however often it is tapped`() {
        whenever(internetMedia.canReach(peerID)).thenReturn(true)
        manager.sendImageNote(peerID, null, file.absolutePath)
        val id = state.privateChats.value[peerID].orEmpty().single().id
        AppStateStore.updatePrivateMessageStatus(id, DeliveryStatus.Failed("offline"))
        val failed = AppStateStore.privateThread(peerID).single()

        manager.retryFailed(failed, peerID)
        manager.retryFailed(failed, peerID)

        assertEquals(listOf(id), AppStateStore.privateThread(peerID).map { it.id })
        assertEquals(
            DeliveryStatus.PartiallyDelivered(0, 100),
            AppStateStore.privateThread(peerID).single().deliveryStatus
        )
        // The first send and one retry.
        verify(internetMedia, times(2)).send(eq(peerID), any(), eq(id), any())
    }

    @Test
    fun `a retry that waits for the contact can be tapped again after it timed out`() {
        val scheduler = TestCoroutineScheduler()
        val manager = managerWithVirtualTime(scheduler)
        peerIsConnected(true)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)
        val failed = com.bitchat.android.model.BitchatMessage(
            id = "failed-photo", sender = "me", content = file.absolutePath,
            type = BitchatMessageType.Image, timestamp = java.util.Date(0), isPrivate = true,
            deliveryStatus = DeliveryStatus.Failed("offline")
        )
        AppStateStore.addPrivateMessage(peerID, failed)

        manager.retryFailed(failed, peerID)
        manager.retryFailed(failed, peerID)
        verify(mesh, times(1)).initiateNoiseHandshake(peerID)

        scheduler.advanceTimeBy(MediaSendingManager.PENDING_PRIVATE_MEDIA_TIMEOUT_MS + 1)
        assertTrue(manager.attachments.value.isEmpty())
        manager.retryFailed(failed, peerID)
        verify(mesh, times(2)).initiateNoiseHandshake(peerID)
    }

    @Test
    fun `a retry that waited for the contact is dropped if the message arrived meanwhile`() {
        peerIsConnected(true)
        val commits = AtomicInteger(0)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)
            .thenAnswer { invocation ->
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = invocation.getArgument(2),
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        messageID = null
                    ) { commits.incrementAndGet(); true }
                )
            }
        val failed = failedMessage("failed-photo", BitchatMessageType.Image)
        AppStateStore.addPrivateMessage(peerID, failed)

        manager.retryFailed(failed, peerID)
        val delivered = DeliveryStatus.Delivered("old peer", java.util.Date(1))
        AppStateStore.updatePrivateMessageStatus(failed.id, delivered)
        manager.retryPendingPrivateMedia(peerID)

        assertEquals(0, commits.get())
        assertEquals(listOf(failed.id), AppStateStore.privateThread(peerID).map { it.id })
        assertEquals(delivered, AppStateStore.privateThread(peerID).single().deliveryStatus)
    }

    @Test
    fun `a voice note sent again over the mesh under its own ID keeps its place`() {
        peerIsConnected(true)
        val commits = AtomicInteger(0)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenAnswer { invocation ->
                PrivateMediaPreparation.Ready(
                    PreparedPrivateMediaTransfer(
                        transferId = invocation.getArgument(2),
                        wireMode = PrivateMediaWireMode.ENCRYPTED_NOISE_0X20,
                        // Taken from the recording's name, so the same as the first time.
                        messageID = "failed-voice"
                    ) { commits.incrementAndGet(); true }
                )
            }
        val failed = failedMessage("failed-voice", BitchatMessageType.Audio)
        AppStateStore.addPrivateMessage(peerID, failed)

        manager.retryFailed(failed, peerID)

        assertEquals(1, commits.get())
        assertEquals(listOf(failed.id), AppStateStore.privateThread(peerID).map { it.id })
        assertEquals(
            DeliveryStatus.PartiallyDelivered(0, 100),
            AppStateStore.privateThread(peerID).single().deliveryStatus
        )
    }

    private fun failedMessage(id: String, type: BitchatMessageType) =
        com.bitchat.android.model.BitchatMessage(
            id = id, sender = "me", content = file.absolutePath, type = type,
            timestamp = java.util.Date(0), isPrivate = true,
            deliveryStatus = DeliveryStatus.Failed("offline")
        )

    @Test
    fun `a photo for a channel that was left meanwhile goes nowhere`() {
        manager.sendImageNote(null, "#left", file.absolutePath)

        verify(mesh, never()).sendFileBroadcast(any())
        assertTrue(!file.exists())
    }

    @Test
    fun `a failed public photo is sent again in place of the failed one`() {
        manager.sendImageNote(null, null, file.absolutePath)
        val first = state.messages.value.single()

        manager.retryFailedPublic(first)
        verify(mesh, times(1)).sendFileBroadcast(any())

        MessageManager(state).updateMessageDeliveryStatus(first.id, DeliveryStatus.Failed("synthetic"))
        manager.retryFailedPublic(state.messages.value.single())
        verify(mesh, times(2)).sendFileBroadcast(any())
        val second = state.messages.value.single()
        assertTrue(second.id != first.id)
        assertEquals(file.absolutePath, second.content)
    }

    @Test
    fun `sending a failed public photo again keeps the one file both messages show`() {
        val photo = java.io.File(
            org.robolectric.RuntimeEnvironment.getApplication().filesDir, "images/outgoing/photo.jpg"
        )
        photo.parentFile!!.mkdirs()
        file.copyTo(photo, overwrite = true)
        manager.sendImageNote(null, null, photo.absolutePath)
        val first = state.messages.value.single()
        MessageManager(state).updateMessageDeliveryStatus(first.id, DeliveryStatus.Failed("synthetic"))

        manager.retryFailedPublic(state.messages.value.single())

        assertTrue(state.messages.value.single().id != first.id)
        assertTrue(photo.isFile)
    }

    @Test
    fun `a failed public photo whose file is gone stays and says why`() {
        manager.sendImageNote(null, null, file.absolutePath)
        val messages = MessageManager(state)
        messages.updateMessageDeliveryStatus(
            state.messages.value.single().id, DeliveryStatus.Failed("synthetic")
        )
        val failed = state.messages.value.single()
        file.delete()

        manager.retryFailedPublic(failed)

        verify(mesh, times(1)).sendFileBroadcast(any())
        assertEquals(
            listOf(failed.content, text(R.string.media_retry_file_gone)),
            state.messages.value.map { it.content }
        )
        // The notice did not make the photo look sent.
        assertEquals(failed.deliveryStatus, state.messages.value.first().deliveryStatus)
    }

    @Test
    fun `a photo cancelled in the public chat does not come back with the next message`() {
        whenever(mesh.cancelFileTransfer(any())).thenReturn(true)
        manager.sendImageNote(null, null, file.absolutePath)

        manager.cancelMediaSend(state.messages.value.single().id)
        MessageManager(state).addSystemMessage("next")

        assertEquals(listOf("next"), state.messages.value.map { it.content })
    }

    @Test
    fun `a recording too long to send again is shown to its author only`() {
        file.writeBytes(ByteArray(LiveVideoLimits.MAX_VIDEO_FILE_BYTES.toInt() + 1))
        var done = 0

        manager.sendStreamRecording(null, null, file.absolutePath) { done++ }

        verify(mesh, never()).sendFileBroadcast(any())
        val shown = state.messages.value.single()
        assertEquals(BitchatMessageType.Video, shown.type)
        assertTrue(shown.isFromSelf(mesh.myPeerID))
        assertEquals(1, done)
    }

    @Test
    fun `a clip that did not reach the chat waits above the field`() {
        val scheduler = TestCoroutineScheduler()
        val manager = managerWithVirtualTime(scheduler)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)
        peerIsConnected(true)
        val clip = ComposerAttachment(file.absolutePath, AttachmentKind.Video)

        manager.attach(peerID, null, clip)
        manager.sendAttachment(peerID, null) {}
        scheduler.advanceTimeBy(MediaSendingManager.PENDING_PRIVATE_MEDIA_TIMEOUT_MS + 1)
        scheduler.runCurrent()

        assertEquals(mapOf(attachmentChat(peerID, null) to clip), manager.attachments.value)
    }

    /** The transfer of the one public message, as the mesh reports on it. */
    private fun report(event: (transferID: String) -> TransferProgressEvent) {
        val sent = argumentCaptor<BitchatFilePacket>()
        verify(mesh).sendFileBroadcast(sent.capture())
        manager.handleTransferProgressEvent(event(MeshPacketUtils.sha256Hex(sent.firstValue.encode()!!)))
    }

    @Test
    fun `a photo no link takes stops loading and can still arrive`() {
        manager.sendImageNote(null, null, file.absolutePath)
        assertTrue(state.messages.value.single().deliveryStatus is DeliveryStatus.PartiallyDelivered)

        report { TransferProgressEvent(it, 0, 0, completed = false, unsent = true) }
        assertEquals(DeliveryStatus.Sent, state.messages.value.single().deliveryStatus)

        report { TransferProgressEvent(it, 1, 1, completed = true) }
        assertTrue(state.messages.value.single().deliveryStatus is DeliveryStatus.Delivered)
    }

    @Test
    fun `an attachment is sent only to the chat it was chosen in and only once`() {
        val attachment = ComposerAttachment(file.absolutePath, AttachmentKind.Photo)
        manager.attach(null, null, attachment)
        var done = 0

        manager.sendAttachment(null, "#other") { done++ }
        verify(mesh, never()).sendFileBroadcast(any())

        manager.sendAttachment(null, null) { done++ }
        manager.sendAttachment(null, null) { done++ }
        verify(mesh, times(1)).sendFileBroadcast(any())
        assertEquals(3, done)
        assertTrue(manager.attachments.value.isEmpty())
        assertTrue(file.exists())
    }

    @Test
    fun `an attachment that is removed or replaced or wiped leaves no file behind`() {
        val replacement = kotlin.io.path.createTempFile("replacement", ".jpg").toFile()
        manager.attach(peerID, null, ComposerAttachment(file.absolutePath, AttachmentKind.Photo))
        manager.attach(peerID, null, ComposerAttachment(replacement.absolutePath, AttachmentKind.Photo))
        assertTrue(!file.exists() && replacement.exists())

        manager.removeAttachment(peerID, null)
        assertTrue(!replacement.exists() && manager.attachments.value.isEmpty())

        file.writeBytes(ByteArray(1))
        manager.attach(peerID, null, ComposerAttachment(file.absolutePath, AttachmentKind.Photo))
        manager.clearPendingPrivateMediaConsent()
        assertTrue(!file.exists() && manager.attachments.value.isEmpty())
    }

    @Test
    fun `a chat knows that its photo waits for a secure connection`() {
        val scheduler = TestCoroutineScheduler()
        val manager = managerWithVirtualTime(scheduler)
        peerIsConnected(true)
        whenever(mesh.prepareFilePrivate(eq(peerID), any(), any(), eq(false)))
            .thenReturn(PrivateMediaPreparation.NeedsHandshake)

        manager.sendImageNote(peerID, null, file.absolutePath)
        assertEquals(peerID, manager.waitingConversationID.value)

        scheduler.advanceTimeBy(MediaSendingManager.PENDING_PRIVATE_MEDIA_TIMEOUT_MS + 1)
        assertEquals(null, manager.waitingConversationID.value)
    }

    @Test
    fun `retrying a failed group walkie voice note clears autoplay flag and streamedLiveOverMesh`() {
        val groupID = com.bitchat.android.groups.GroupIds.peerID(ByteArray(16) { (it + 1).toByte() })
        val burstHex = "0102030405060708"
        val voiceFile = kotlin.io.path.createTempDirectory("group-retry").toFile()
            .resolve("voice_${burstHex}.m4a")
            .apply { writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03)) }
        try {
            val capturedOptions = mutableListOf<com.bitchat.android.features.media.remote.WalkieMediaSendOptions?>()
            whenever(internetMedia.canReach(groupID)).thenReturn(true)
            whenever(internetMedia.rejectionReason(any())).thenReturn(null)
            whenever(internetMedia.send(eq(groupID), any(), any(), any(), any())).thenAnswer { invocation ->
                capturedOptions += invocation.getArgument<com.bitchat.android.features.media.remote.WalkieMediaSendOptions?>(4)
                Unit
            }
            val failed = com.bitchat.android.model.BitchatMessage(
                id = "FAILED-GROUP-WALKIE",
                wireMessageID = "FAILED-GROUP-WALKIE",
                sender = "me",
                content = voiceFile.absolutePath,
                type = BitchatMessageType.Audio,
                timestamp = java.util.Date(0),
                isPrivate = true,
                deliveryStatus = DeliveryStatus.Failed("offline")
            )
            AppStateStore.addPrivateMessage(groupID, failed)

            manager.retryFailed(failed, groupID)

            val options = capturedOptions.single()
            assertNotNull(options)
            assertEquals(false, options!!.streamedLiveOverMesh)
            assertNotNull(options.walkiePtt)
            assertEquals(burstHex, options.walkiePtt!!.burstIDHex)
            assertEquals(false, options.walkiePtt!!.isAutoplayPtt)
            assertEquals(true, options.walkiePtt!!.isFinal)
        } finally {
            voiceFile.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun `clearing a channel while a failed retry is in flight deletes the file without resurrecting the row`() {
        val photo = File(org.robolectric.RuntimeEnvironment.getApplication().filesDir, "images/outgoing/retry-clear.jpg")
        photo.parentFile!!.mkdirs()
        file.copyTo(photo, overwrite = true)
        val messages = MessageManager(state)
        val failed = failedMessage("FAILED-CH-CLEAR", BitchatMessageType.Image)
            .copy(content = photo.absolutePath, isPrivate = false, channel = "#team", author = MessageAuthor.Me)
        state.setJoinedChannels(setOf("#team"))
        messages.addChannelMessage("#team", failed)
        whenever(channelManager.refuseSendIfPasswordProtected("#team", "FAILED-CH-CLEAR")).thenAnswer {
            messages.clearChannelMessages("#team")
            false
        }
        try {
            manager.retryFailedPublic(failed)
            verify(mesh, never()).sendFileBroadcast(any())
            assertTrue(state.getChannelMessagesValue()["#team"].orEmpty().isEmpty())
            assertFalse(photo.exists())
        } finally {
            photo.delete()
        }
    }

    @Test
    fun `missing-file channel retry posts notice only while the failed message still exists`() {
        val messages = MessageManager(state)
        val missing = File(org.robolectric.RuntimeEnvironment.getApplication().filesDir, "images/outgoing/missing.jpg")
        val failed = failedMessage("FAILED-GONE", BitchatMessageType.Image)
            .copy(content = missing.absolutePath, isPrivate = false, channel = "#team", author = MessageAuthor.Me)
        state.setCurrentChannel("#other")

        messages.addChannelMessage("#team", failed)
        manager.retryFailedPublic(failed)
        assertTrue(state.getChannelMessagesValue()["#team"].orEmpty().any { it.content == text(R.string.media_retry_file_gone) })

        AppStateStore.clearChannelMessages("#team", remove = true)
        state.setUnreadChannelMessages(emptyMap())
        manager.retryFailedPublic(failed)
        assertFalse("#team" in AppStateStore.channelMessages.value)
        assertEquals(null, state.getUnreadChannelMessagesValue()["#team"])
    }

    @Test
    fun `retrying in an unjoined channel skips direct file deletion`() {
        val messages = MessageManager(state)
        val failed = failedMessage("FAILED-CH-LEAVE", BitchatMessageType.Image)
            .copy(isPrivate = false, channel = "#team", author = MessageAuthor.Me)
        messages.addChannelMessage("#team", failed)
        state.setJoinedChannels(setOf("#other"))

        manager.retryFailedPublic(failed)

        verify(channelManager, never()).refuseSendIfPasswordProtected(any(), anyOrNull())
        verify(mesh, never()).sendFileBroadcast(any())
        assertTrue(file.exists())
    }

    /** A manager whose pending-send timeout runs on [scheduler]'s virtual clock. */
    private fun text(id: Int): String = EnglishStrings.get(id)

    private fun managerWithVirtualTime(scheduler: TestCoroutineScheduler): MediaSendingManager {
        val dispatcher = UnconfinedTestDispatcher(scheduler)
        return MediaSendingManager(
            state,
            MessageManager(state),
            mock(),
            CoroutineScope(SupervisorJob() + dispatcher),
            internetMedia = internetMedia,
            mediaWorkDispatcher = dispatcher,
            getString = { id -> EnglishStrings.get(id) },
            getMeshService = { mesh }
        )
    }

    private fun peerIsConnected(isConnected: Boolean) {
        whenever(mesh.getPeerInfo(peerID)).thenReturn(
            PeerInfo(
                id = peerID,
                nickname = "old peer",
                isConnected = isConnected,
                isDirectConnection = true,
                noisePublicKey = null,
                signingPublicKey = null,
                isVerifiedNickname = true,
                lastSeen = 0L
            )
        )
    }
}
