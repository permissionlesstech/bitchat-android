package com.bitchat.android.features.media.remote

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import com.bitchat.android.R
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.WalkiePttPayload
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ConversationRepository
import com.bitchat.android.services.InMemoryConversationStorageCipher
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.services.MessageRouter.InternetSendResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowBitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class RemoteMediaServiceTest {
    /** Unit tests run without the app's resources, so each text is represented by its ID. */
    private val resources = mock<Resources> {
        on { getString(any()) } doAnswer { "text ${it.getArgument<Int>(0)}" }
        on { getString(any(), any()) } doAnswer { it.arguments.joinToString(" ") }
    }
    private val context: Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getResources(): Resources = this@RemoteMediaServiceTest.resources
    }
    private val contact = "8877665544332211"
    private val databaseName = "remote-media-${UUID.randomUUID()}.db"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val router = mock<MessageRouter>()
    private val groups = mock<GroupMediaRoute>()
    private val group = GroupIds.peerID(ByteArray(16) { 7 })
    private var isTrusted = true
    private var routeReady = CompletableDeferred(true)
    private lateinit var server: MockWebServer
    private lateinit var repository: ConversationRepository
    private lateinit var service: RemoteMediaService

    @Before
    fun setUp() {
        ShadowBitmapFactory.setAllowInvalidImageData(false)
        server = MockWebServer().also { it.start() }
        repository = ConversationRepository(
            context = context,
            dispatcher = Dispatchers.Unconfined,
            databaseName = databaseName,
            storageCipher = InMemoryConversationStorageCipher()
        )
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(repository)
        whenever(router.sendOverInternet(any(), any(), any(), any())).thenReturn(InternetSendResult.SENT)
        service = RemoteMediaService(
            context = context,
            blossom = BlossomClient(
                servers = listOf(server.url("/").toString().removeSuffix("/")),
                sharedHttpClient = { OkHttpClient() },
                awaitRoute = { routeReady.await() },
                validateUrl = { it.toHttpUrlOrNull() },
                dns = Dns.SYSTEM
            ),
            router = { router },
            isTrustedSender = { isTrusted },
            scope = scope,
            groups = groups
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
        AppStateStore.clear()
        AppStateStore.setConversationRepositoryForTest(null)
        repository.closeForTest()
        context.deleteDatabase(databaseName)
        incomingFiles().forEach(File::delete)
    }

    @Test
    fun `photo travels encrypted from sender to receiver`(): Unit = runBlocking {
        val photo = jpeg(32, 24)
        storeMessage(outgoing("photo"))
        server.enqueue(uploaded("/stored"))

        service.send(contact, "bob", "photo", file(photo))

        awaitMessage("photo") { it.deliveryStatus == DeliveryStatus.Sent }
        val marker = argumentCaptor<String>()
        verify(router).sendOverInternet(marker.capture(), eq(contact), eq("bob"), eq("photo"))
        val blob = server.takeRequest().body!!.toByteArray()
        assertFalse(Buffer().write(blob).indexOf(Buffer().write(photo, 0, 64).readByteString()) >= 0)

        // The receiving side starts from nothing but the message text.
        storeMessage(received("received", marker.firstValue))
        server.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())
        service.loadIfTrusted(message("received"))

        val loaded = awaitMessage("received") { it.content != marker.firstValue }
        assertArrayEquals(photo, File(loaded.content).readBytes())
        assertNull(loadState("received"))

        // It must still be the local file after a restart.
        val stored = repository.loadConversationAndWait(contact)!!.chats.values.flatten()
        assertEquals(loaded.content, stored.single { it.id == "received" }.content)
    }

    @Test
    fun `voice note for a group goes out as a group message with the same ID`(): Unit = runBlocking {
        whenever(groups.isMember(group)).thenReturn(true)
        whenever(groups.send(any(), any(), any(), anyOrNull())).thenReturn(true)
        storeMessage(outgoing("note"), group)
        server.enqueue(uploaded("/stored"))
        assertTrue(service.canReach(group))

        service.send(group, "Trip", "note", voiceNote("voice_note.m4a"))

        scope.coroutineContext.job.children.forEach { it.join() }
        val marker = argumentCaptor<String>()
        verify(groups).send(eq(group), eq("note"), marker.capture(), eq(null))
        assertEquals("voice_note.m4a", RemoteMediaReference.parse(marker.firstValue)!!.fileName)
        // Whom it reached is for the group to say.
        assertTrue(message("note").deliveryStatus is DeliveryStatus.PartiallyDelivered)
        verify(router, never()).sendOverInternet(any(), any(), any(), any())
    }

    @Test
    fun `walkie options forward walkiePtt payload into group route`(): Unit = runBlocking {
        whenever(groups.isMember(group)).thenReturn(true)
        whenever(groups.send(any(), any(), any(), anyOrNull())).thenReturn(true)
        val ptt = WalkiePttPayload.fromBurstIdHex("0102030405060708", durationMs = 2_400L)!!
        storeMessage(outgoing("walkie"), group)
        server.enqueue(uploaded("/stored"))

        service.send(
            group,
            "Trip",
            "walkie",
            voiceNote("voice_0102030405060708.m4a"),
            WalkieMediaSendOptions(walkiePtt = ptt, streamedLiveOverMesh = false)
        )

        scope.coroutineContext.job.children.forEach { it.join() }
        val marker = argumentCaptor<String>()
        verify(groups).send(eq(group), eq("walkie"), marker.capture(), eq(ptt))
        assertEquals(
            "voice_0102030405060708.m4a",
            RemoteMediaReference.parse(marker.firstValue)!!.fileName
        )
    }

    @Test
    fun `internet-only group walkie upload failure marks failed and reports error`(): Unit = runBlocking {
        whenever(groups.isMember(group)).thenReturn(true)
        val ptt = WalkiePttPayload.fromBurstIdHex("0102030405060708", durationMs = 1_800L)!!
        storeMessage(outgoing("internet-walkie"), group)
        server.enqueue(MockResponse.Builder().code(500).build())

        service.send(
            group,
            "Trip",
            "internet-walkie",
            voiceNote("voice_0102030405060708.m4a"),
            WalkieMediaSendOptions(walkiePtt = ptt, streamedLiveOverMesh = false)
        )

        val failed = awaitMessage("internet-walkie") { it.deliveryStatus is DeliveryStatus.Failed }
        assertTrue(failed.deliveryStatus is DeliveryStatus.Failed)
        withTimeout(TIMEOUT_MS) {
            AppStateStore.privateMessages.first { chats ->
                chats[group].orEmpty().any {
                    it.isAppNotice &&
                        "text ${R.string.remote_media_error_server}" in it.content
                }
            }
        }
        verify(groups, never()).send(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `mesh-streamed group walkie upload failure still counts as sent`(): Unit = runBlocking {
        whenever(groups.isMember(group)).thenReturn(true)
        val ptt = WalkiePttPayload.fromBurstIdHex("0102030405060708", durationMs = 1_800L)!!
        storeMessage(outgoing("mesh-walkie"), group)
        server.enqueue(MockResponse.Builder().code(500).build())

        service.send(
            group,
            "Trip",
            "mesh-walkie",
            voiceNote("voice_0102030405060708.m4a"),
            WalkieMediaSendOptions(walkiePtt = ptt, streamedLiveOverMesh = true)
        )

        awaitMessage("mesh-walkie") { it.deliveryStatus == DeliveryStatus.Sent }
        assertEquals(1, AppStateStore.privateMessages.value[group]!!.size)
    }

    @Test
    fun `without a server a group note counts as sent only if it was heard live`(): Unit = runBlocking {
        whenever(groups.isMember(group)).thenReturn(true)
        storeMessage(outgoing("live"), group)
        storeMessage(outgoing("recorded"), group)
        repeat(2) { server.enqueue(MockResponse.Builder().code(500).build()) }

        service.send(group, "Trip", "live", voiceNote("voice_0102030405060708.m4a"))
        awaitMessage("live") { it.deliveryStatus == DeliveryStatus.Sent }
        service.send(group, "Trip", "recorded", voiceNote("voice_note.m4a"))
        awaitMessage("recorded") { it.deliveryStatus is DeliveryStatus.Failed }
    }

    @Test
    fun `leaving the group during the upload fails the note without a word in the chat`(): Unit =
        runBlocking {
            storeMessage(outgoing("note"), group)
            server.enqueue(uploaded("/stored"))

            service.send(group, "Trip", "note", voiceNote("voice_0102030405060708.m4a"))

            awaitMessage("note") { it.deliveryStatus is DeliveryStatus.Failed }
            assertEquals(1, AppStateStore.privateMessages.value[group]!!.size)
        }

    @Test
    fun `upload failure marks the message failed and says why`(): Unit = runBlocking {
        storeMessage(outgoing("photo"))
        server.enqueue(MockResponse.Builder().code(500).build())

        service.send(contact, "bob", "photo", file(jpeg(8, 8)))

        awaitMessage("photo") { it.deliveryStatus is DeliveryStatus.Failed }
        withTimeout(TIMEOUT_MS) {
            AppStateStore.privateMessages.first { chats ->
                chats.values.flatten().any {
                    it.isAppNotice &&
                        "text ${R.string.remote_media_error_server}" in it.content
                }
            }
        }
        verify(router, never()).sendOverInternet(any(), any(), any(), any())
    }

    @Test
    fun `contact lost during the upload fails the message`(): Unit = runBlocking {
        whenever(router.sendOverInternet(any(), any(), any(), any())).thenReturn(InternetSendResult.UNREACHABLE)
        storeMessage(outgoing("photo"))
        server.enqueue(uploaded("/stored"))

        service.send(contact, "bob", "photo", file(jpeg(8, 8)))

        awaitMessage("photo") { it.deliveryStatus is DeliveryStatus.Failed }
        scope.coroutineContext.job.children.forEach { it.join() }
        assertTrue(AppStateStore.privateMessages.value[contact]!!.any { it.isAppNotice })
    }

    @Test
    fun `cancelled upload never reaches the recipient`(): Unit = runBlocking {
        routeReady = CompletableDeferred()
        storeMessage(outgoing("photo"))
        service.send(contact, "bob", "photo", file(jpeg(8, 8)))

        assertTrue(service.cancel("photo"))
        assertFalse(service.cancel("photo"))
        service.cancelAll()

        routeReady.complete(true)
        assertEquals(0, server.requestCount)
        verify(router, never()).sendOverInternet(any(), any(), any(), any())
    }

    @Test
    fun `blocked direct upload fails silently before Blossom or at router handoff`(): Unit = runBlocking {
        whenever(router.isPeerBlockedFailClosed(contact)).thenReturn(true)
        storeMessage(outgoing("pre-blocked"))

        service.send(contact, "bob", "pre-blocked", file(jpeg(8, 8)))

        awaitMessage("pre-blocked") { it.deliveryStatus is DeliveryStatus.Failed }
        scope.coroutineContext.job.children.forEach { it.join() }
        assertEquals(0, server.requestCount)
        assertEquals(1, AppStateStore.privateMessages.value[contact]!!.size)
        verify(router, never()).sendOverInternet(any(), any(), any(), any())

        whenever(router.isPeerBlockedFailClosed(contact)).thenReturn(false)
        whenever(router.sendOverInternet(any(), any(), any(), eq("at-router"))).thenReturn(InternetSendResult.BLOCKED)
        storeMessage(outgoing("at-router"))
        server.enqueue(uploaded("/stored"))

        service.send(contact, "bob", "at-router", file(jpeg(8, 8)))

        awaitMessage("at-router") { it.deliveryStatus is DeliveryStatus.Failed }
        scope.coroutineContext.job.children.forEach { it.join() }
        assertEquals(2, AppStateStore.privateMessages.value[contact]!!.size)
        assertFalse(AppStateStore.privateMessages.value[contact]!!.any { it.isAppNotice })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `cancelUploadsForPeerScopes cancels matching direct upload synchronously before status updates and skips groups`(): Unit =
        runBlocking {
            val otherContact = "1122334455667788"
            val releaseUploads = CompletableDeferred<String>()
            val dispatcher = StandardTestDispatcher()
            withMockBlossom({ _, _ -> releaseUploads.await() }, dispatcher) { testService, _ ->
                whenever(groups.isMember(group)).thenReturn(true)
                whenever(groups.send(any(), any(), any(), anyOrNull())).thenReturn(true)
                storeMessage(outgoing("direct"), contact)
                storeMessage(outgoing("other"), otherContact)
                storeMessage(outgoing("group-note"), group)

                testService.send(contact, "bob", "direct", file(ByteArray(4)))
                testService.send(otherContact, "carol", "other", file(ByteArray(4)))
                testService.send(group, "Trip", "group-note", voiceNote("voice_note.m4a"))
                dispatcher.scheduler.runCurrent()

                testService.cancelUploadsForPeerScopes(setOf(" ${contact.uppercase()} ", group))
                assertFalse(message("direct").deliveryStatus is DeliveryStatus.Failed)
                releaseUploads.complete(server.url("/stored").toString())
                dispatcher.scheduler.advanceUntilIdle()

                verify(groups).send(eq(group), eq("group-note"), any(), eq(null))
                verify(router).sendOverInternet(any(), eq(otherContact), eq("carol"), eq("other"))
                verify(router, never()).sendOverInternet(any(), eq(contact), any(), any())
                assertEquals(DeliveryStatus.Sent, message("other").deliveryStatus)
                assertTrue(message("direct").deliveryStatus is DeliveryStatus.Failed)
                assertEquals(1, AppStateStore.privateMessages.value[contact]!!.size)
            }
        }

    @Test
    fun `late progress and late failure after block cancellation leave failed status and retry unaffected`(): Unit =
        runBlocking {
            val progress = mutableListOf<(Long) -> Unit>()
            val allowFirstThrow = CompletableDeferred<Unit>()
            val secondUpload = CompletableDeferred<String>()
            var blobSize = 0L
            withMockBlossom({ blob, onProgress ->
                blobSize = blob.size.toLong()
                progress += onProgress
                if (progress.size == 1) {
                    try {
                        CompletableDeferred<String>().await()
                    } catch (_: CancellationException) {
                        withContext(NonCancellable) { allowFirstThrow.await() }
                        throw IOException("late socket error")
                    }
                } else {
                    secondUpload.await()
                }
            }) { testService, testScope ->
                val photo = file(ByteArray(4))
                storeMessage(outgoing("photo"))
                testService.send(contact, "bob", "photo", photo)
                progress[0](blobSize / 4)

                var retriedOnFailed = false
                val retryCollector = testScope.launch {
                    AppStateStore.privateMessages.collect { chats ->
                        if (!retriedOnFailed && chats[contact].orEmpty().any {
                                it.id == "photo" && it.deliveryStatus is DeliveryStatus.Failed
                            }
                        ) {
                            retriedOnFailed = true
                            progress[0](blobSize / 2)
                            assertTrue(message("photo").deliveryStatus is DeliveryStatus.Failed)
                            whenever(router.isPeerBlockedFailClosed(contact)).thenReturn(false)
                            testService.send(contact, "bob", "photo", photo)
                        }
                    }
                }
                whenever(router.isPeerBlockedFailClosed(contact)).thenReturn(true)
                testService.cancelUploadsForPeerScopes(setOf(contact))
                retryCollector.cancel()
                assertTrue(retriedOnFailed)

                progress[1](blobSize / 2)
                val retryStatus = message("photo").deliveryStatus
                assertTrue(retryStatus is DeliveryStatus.PartiallyDelivered)
                allowFirstThrow.complete(Unit)
                assertEquals(retryStatus, message("photo").deliveryStatus)
                assertEquals(1, AppStateStore.privateMessages.value[contact]!!.size)

                secondUpload.complete(server.url("/stored").toString())
                assertEquals(DeliveryStatus.Sent, message("photo").deliveryStatus)
                verify(router).sendOverInternet(any(), eq(contact), eq("bob"), eq("photo"))
            }
        }

    private suspend fun withMockBlossom(
        onUpload: suspend (ByteArray, (Long) -> Unit) -> String,
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        block: suspend (RemoteMediaService, CoroutineScope) -> Unit
    ) {
        val mockBlossom = mock<BlossomClient> {
            on { upload(any(), any(), any()) } doSuspendableAnswer { inv ->
                onUpload(inv.getArgument(0), inv.getArgument(2))
            }
        }
        val testScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            block(RemoteMediaService(context, mockBlossom, { router }, { true }, testScope, groups), testScope)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun `strangers cannot trigger a download`(): Unit = runBlocking {
        isTrusted = false
        storeMessage(received("received", markerFor(jpeg(8, 8)).first))

        service.loadIfTrusted(message("received"))
        service.cancelAll()

        assertNull(loadState("received"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `tap loads media from a stranger and can be repeated after a failure`(): Unit = runBlocking {
        isTrusted = false
        val photo = jpeg(8, 8)
        val (marker, blob) = markerFor(photo)
        storeMessage(received("received", marker))

        server.enqueue(MockResponse.Builder().code(503).build())
        service.load(message("received"))
        awaitFailure("received")

        server.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())
        awaitIdleThenLoad("received")
        val loaded = awaitMessage("received") { it.content != marker }
        assertArrayEquals(photo, File(loaded.content).readBytes())
    }

    @Test
    fun `automatic loading does not repeat a failed download`(): Unit = runBlocking {
        storeMessage(received("received", markerFor(jpeg(8, 8)).first))
        server.enqueue(MockResponse.Builder().code(404).build())
        service.load(message("received"))
        awaitFailure("received")

        service.loadIfTrusted(message("received"))

        assertEquals(1, server.requestCount)
    }

    @Test
    fun `file that is not a safe image is not stored`(): Unit = runBlocking {
        val unsafe = mapOf("garbage" to "not an image".toByteArray(), "huge" to jpeg(4097, 1))
        unsafe.forEach { (id, content) ->
            val (marker, blob) = markerFor(content)
            storeMessage(received(id, marker))
            server.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())

            service.load(message(id))

            awaitFailure(id)
            assertEquals(marker, message(id).content)
        }
        assertTrue(incomingFiles().isEmpty())
    }

    @Test
    fun `references to other kinds of files are not fetched`(): Unit = runBlocking {
        val sealed = RemoteMediaCipher.seal("synthetic document".toByteArray())
        val marker = sealed
            .referenceAt(server.url("/stored").toString(), "application/pdf", "notes.pdf")
            .encode()
        storeMessage(received("document", marker).copy(type = BitchatMessageType.File))

        service.load(message("document"))

        awaitFailure("document")
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `file of a message deleted meanwhile is removed`(): Unit = runBlocking {
        val (marker, blob) = markerFor(jpeg(8, 8))
        server.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())

        service.load(received("deleted", marker))

        awaitFailure("deleted")
        assertTrue(incomingFiles().isEmpty())
    }

    @Test
    fun `colliding remote media download cannot overwrite another message`(): Unit = runBlocking {
        val victim = BitchatMessage(
            id = "victim-msg",
            sender = "alice",
            content = "Meet at 5pm",
            type = BitchatMessageType.Message,
            timestamp = Date(1),
            isPrivate = true,
            senderPeerID = contact
        )
        storeMessage(victim, contact)
        val (marker, blob) = markerFor(jpeg(8, 8))
        server.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())
        val spoofed = received("victim-msg", marker).copy(
            sender = "mallory",
            senderPeerID = "1122334455667788"
        )

        service.load(spoofed)

        awaitFailure("victim-msg")
        assertTrue(incomingFiles().isEmpty())
        assertEquals("Meet at 5pm", message("victim-msg").content)
        val stored = repository.loadConversationAndWait(contact)!!.chats.values.flatten()
        assertEquals("Meet at 5pm", stored.single { it.id == "victim-msg" }.content)
    }

    @Test
    fun `live voice group note that falls back to remote reference still downloads`(): Unit = runBlocking {
        val audio = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val sealed = RemoteMediaCipher.seal(audio)
        val marker = sealed
            .referenceAt(server.url("/stored").toString(), "audio/mp4", "voice_0102030405060708.m4a")
            .encode()
        val liveAbsorbed = BitchatMessage(
            id = "group-voice-1",
            sender = "alice",
            content = "/cache/voice_live_0102030405060708_peer_1.aac",
            type = BitchatMessageType.Audio,
            timestamp = Date(1),
            isPrivate = true,
            senderPeerID = contact,
            wireMessageID = "group-voice-1"
        )
        storeMessage(liveAbsorbed, group)
        val fallbackNote = liveAbsorbed.copy(content = marker)
        AppStateStore.upsertPrivateMessage(group, fallbackNote)
        server.enqueue(MockResponse.Builder().body(Buffer().write(sealed.blob)).build())

        service.load(fallbackNote)

        val loaded = awaitMessage("group-voice-1") { it.content != marker }
        try {
            assertArrayEquals(audio, File(loaded.content).readBytes())
            val stored = repository.loadConversationAndWait(group)!!.chats.values.flatten()
            assertEquals(loaded.content, stored.single { it.id == "group-voice-1" }.content)
        } finally {
            File(loaded.content).delete()
        }
    }

    @Test
    fun `same sender reusing a live voice ID in another group cannot overwrite first group recording`(): Unit =
        runBlocking {
            val audio = byteArrayOf(9, 8, 7, 6, 5, 4, 3, 2)
            val sealed = RemoteMediaCipher.seal(audio)
            val marker = sealed
                .referenceAt(server.url("/stored").toString(), "audio/mp4", "voice_0102030405060708.m4a")
                .encode()
            val livePath = "/cache/voice_live_0102030405060708_peer_1.aac"
            val groupARow = BitchatMessage(
                id = "group-voice-shared",
                sender = "alice",
                content = livePath,
                type = BitchatMessageType.Audio,
                timestamp = Date(1),
                isPrivate = true,
                senderPeerID = contact,
                wireMessageID = "group-voice-shared"
            )
            storeMessage(groupARow, group)
            val otherGroup = GroupIds.peerID(ByteArray(16) { 8 })
            val spoofedInOtherGroup = groupARow.copy(content = marker)
            AppStateStore.clear()
            AppStateStore.restorePrivateConversations(
                com.bitchat.android.services.PersistedConversationSnapshot(
                    chats = mapOf(otherGroup to listOf(spoofedInOtherGroup)),
                    arrivalOrder = listOf(spoofedInOtherGroup.id),
                    deletedMessageIDs = emptySet()
                )
            )
            server.enqueue(MockResponse.Builder().body(Buffer().write(sealed.blob)).build())

            service.load(spoofedInOtherGroup)

            awaitFailure("group-voice-shared")
            val stored = repository.loadConversationAndWait(group)!!.chats.values.flatten()
            assertEquals(livePath, stored.single { it.id == "group-voice-shared" }.content)
        }

    @Test
    fun `loadForWalkie downloads and decrypts audio for tuned group member without favorite`(): Unit =
        runBlocking {
            isTrusted = false
            val audio = "synthetic-walkie-aac-payload".toByteArray()
            val (marker, blob) = audioMarkerFor(audio, "voice_0102030405060708.m4a")
            storeMessage(receivedAudio("walkie-tuned", marker), group)
            server.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())

            val ready = CompletableDeferred<File?>()
            service.loadForWalkie(
                message("walkie-tuned"),
                group,
                allowGroupMemberWithoutFavorite = true
            ) { ready.complete(it) }

            val file = withTimeout(TIMEOUT_MS) { ready.await() }
            assertNotNull(file)
            assertTrue(file!!.isFile)
            assertArrayEquals(audio, file.readBytes())
            assertEquals(file.absolutePath, message("walkie-tuned").content)
            assertNull(loadState("walkie-tuned"))
        }

    @Test
    fun `loadForWalkie refuses untrusted sender when group is not tuned`(): Unit = runBlocking {
        isTrusted = false
        val (marker, _) = audioMarkerFor("synthetic-audio".toByteArray(), "voice_0102030405060708.m4a")
        storeMessage(receivedAudio("walkie-untrusted", marker), group)

        val ready = CompletableDeferred<File?>()
        service.loadForWalkie(
            message("walkie-untrusted"),
            group,
            allowGroupMemberWithoutFavorite = false
        ) { ready.complete(it) }

        assertNull(withTimeout(TIMEOUT_MS) { ready.await() })
        assertEquals(0, server.requestCount)
        assertEquals(marker, message("walkie-untrusted").content)
    }

    @Test
    fun `loadForWalkie allows trusted sender even when group is not tuned`(): Unit = runBlocking {
        isTrusted = true
        val audio = "synthetic-trusted-walkie".toByteArray()
        val (marker, blob) = audioMarkerFor(audio, "voice_aabbccddeeff0011.m4a")
        storeMessage(receivedAudio("walkie-trusted", marker), group)
        server.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())

        val ready = CompletableDeferred<File?>()
        service.loadForWalkie(
            message("walkie-trusted"),
            group,
            allowGroupMemberWithoutFavorite = false
        ) { ready.complete(it) }

        val file = withTimeout(TIMEOUT_MS) { ready.await() }
        assertNotNull(file)
        assertArrayEquals(audio, file!!.readBytes())
    }

    @Test
    fun `loadForWalkie reports null on download failure`(): Unit = runBlocking {
        isTrusted = false
        val (marker, _) = audioMarkerFor("synthetic-audio".toByteArray(), "voice_0102030405060708.m4a")
        storeMessage(receivedAudio("walkie-fail", marker), group)
        server.enqueue(MockResponse.Builder().code(503).build())

        val ready = CompletableDeferred<File?>()
        service.loadForWalkie(
            message("walkie-fail"),
            group,
            allowGroupMemberWithoutFavorite = true
        ) { ready.complete(it) }

        assertNull(withTimeout(TIMEOUT_MS) { ready.await() })
        awaitFailure("walkie-fail")
    }

    @Test
    fun `loadForWalkie returns already-downloaded local file without hitting network`(): Unit =
        runBlocking {
            isTrusted = false
            val localFile = File(context.cacheDir, "files/incoming/existing_walkie.m4a").apply {
                parentFile?.mkdirs()
                writeBytes("already-local".toByteArray())
            }
            storeMessage(receivedAudio("walkie-local", localFile.absolutePath), group)

            val ready = CompletableDeferred<File?>()
            service.loadForWalkie(
                message("walkie-local"),
                group,
                allowGroupMemberWithoutFavorite = false
            ) { ready.complete(it) }

            val result = withTimeout(TIMEOUT_MS) { ready.await() }
            assertEquals(localFile.absolutePath, result?.absolutePath)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `loadForWalkie joins in-progress download without double-downloading`(): Unit = runBlocking {
        isTrusted = true
        routeReady = CompletableDeferred()
        val audio = "synthetic-shared-download".toByteArray()
        val (marker, blob) = audioMarkerFor(audio, "voice_1122334455667788.m4a")
        storeMessage(receivedAudio("walkie-shared", marker), group)
        server.enqueue(MockResponse.Builder().body(Buffer().write(blob)).build())

        service.load(message("walkie-shared"))
        withTimeout(TIMEOUT_MS) {
            service.loads.first { it["walkie-shared"] == RemoteMediaLoad.Loading }
        }
        val ready = CompletableDeferred<File?>()
        service.loadForWalkie(
            message("walkie-shared"),
            group,
            allowGroupMemberWithoutFavorite = true
        ) { ready.complete(it) }

        routeReady.complete(true)
        val file = withTimeout(TIMEOUT_MS) { ready.await() }
        assertNotNull(file)
        assertArrayEquals(audio, file!!.readBytes())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `loadForWalkie never plays a recording of another chat or sender with the same ID`(): Unit =
        runBlocking {
            val recording = File(context.cacheDir, "files/incoming/private_note.m4a").apply {
                parentFile?.mkdirs()
                writeBytes("private".toByteArray())
            }
            val (marker, _) = audioMarkerFor("synthetic".toByteArray(), "voice_0102030405060708.m4a")
            suspend fun fileFor(message: BitchatMessage): File? {
                server.enqueue(MockResponse.Builder().code(503).build())
                val ready = CompletableDeferred<File?>()
                service.loadForWalkie(message, group, allowGroupMemberWithoutFavorite = true) {
                    ready.complete(it)
                }
                return withTimeout(TIMEOUT_MS) { ready.await() }
            }

            // The recording belongs to a private chat, the clip arrives in a group.
            storeMessage(receivedAudio("shared-id", recording.absolutePath), contact)
            assertNull(fileFor(receivedAudio("shared-id", marker)))

            // The recording belongs to somebody else in the same group.
            storeMessage(receivedAudio("group-id", recording.absolutePath), group)
            assertNull(
                fileFor(receivedAudio("group-id", marker).copy(senderPeerID = "1122334455667788"))
            )
            assertEquals("private", recording.readText())
        }

    @Test
    fun `loadForWalkie ignores non-audio messages`(): Unit = runBlocking {
        val (marker, _) = markerFor(jpeg(8, 8))
        storeMessage(received("not-audio", marker), group)

        val ready = CompletableDeferred<File?>()
        service.loadForWalkie(
            message("not-audio"),
            group,
            allowGroupMemberWithoutFavorite = true
        ) { ready.complete(it) }

        assertNull(withTimeout(TIMEOUT_MS) { ready.await() })
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `only photos and voice notes within the size limit are accepted`() {
        fun reason(mimeType: String, size: Int) =
            service.rejectionReason(file(ByteArray(size), mimeType))

        assertNull(reason("image/jpeg", 10))
        assertNull(reason("audio/mp4", RemoteMediaReference.MAX_PLAINTEXT_BYTES))
        assertNotNull(reason("audio/mp4", RemoteMediaReference.MAX_PLAINTEXT_BYTES + 1))
        assertNotNull(reason("application/pdf", 10))
    }

    // Fixtures

    private fun outgoing(id: String) = BitchatMessage(
        id = id,
        sender = "me",
        content = "/outgoing/$id.jpg",
        type = BitchatMessageType.Image,
        timestamp = Date(0),
        isPrivate = true,
        deliveryStatus = DeliveryStatus.PartiallyDelivered(0, 100)
    )

    private fun received(id: String, marker: String) = BitchatMessage(
        id = id,
        sender = "alice",
        content = marker,
        type = BitchatMessageType.Image,
        timestamp = Date(0),
        isPrivate = true,
        senderPeerID = contact
    )

    private fun receivedAudio(id: String, content: String) = BitchatMessage(
        id = id,
        sender = "alice",
        content = content,
        type = BitchatMessageType.Audio,
        timestamp = Date(0),
        isPrivate = true,
        senderPeerID = contact
    )

    private suspend fun storeMessage(message: BitchatMessage, conversationID: String = contact) =
        assertTrue(AppStateStore.addPrivateMessageDurably(conversationID, message))

    private fun voiceNote(fileName: String) =
        BitchatFilePacket(fileName, 16, "audio/mp4", ByteArray(16))

    private fun message(id: String): BitchatMessage =
        AppStateStore.privateMessages.value.values.flatten().single { it.id == id }

    private suspend fun awaitMessage(
        id: String,
        condition: (BitchatMessage) -> Boolean
    ): BitchatMessage = withTimeout(TIMEOUT_MS) {
        AppStateStore.privateMessages.first { chats ->
            chats.values.flatten().any { it.id == id && condition(it) }
        }
        service.loads.first { it[id] != RemoteMediaLoad.Loading }
        message(id)
    }

    private fun loadState(id: String) = service.loads.value[id]

    private suspend fun awaitFailure(id: String) = withTimeout(TIMEOUT_MS) {
        service.loads.first { it[id] is RemoteMediaLoad.Failed }
        Unit
    }

    /** The failed attempt is reported just before it makes room for the next one. */
    private suspend fun awaitIdleThenLoad(id: String) = withTimeout(TIMEOUT_MS) {
        scope.coroutineContext.job.children.forEach { it.join() }
        service.load(message(id))
    }

    private fun file(content: ByteArray, mimeType: String = "image/jpeg") =
        BitchatFilePacket("photo.jpg", content.size.toLong(), mimeType, content)

    private fun uploaded(path: String) =
        MockResponse.Builder().body("""{"url":"${server.url(path)}"}""").build()

    private fun markerFor(content: ByteArray): Pair<String, ByteArray> {
        val sealed = RemoteMediaCipher.seal(content)
        val reference =
            sealed.referenceAt(server.url("/stored").toString(), "image/jpeg", "photo.jpg")
        return reference.encode() to sealed.blob
    }

    private fun audioMarkerFor(content: ByteArray, fileName: String): Pair<String, ByteArray> {
        val sealed = RemoteMediaCipher.seal(content)
        val reference =
            sealed.referenceAt(server.url("/stored").toString(), "audio/mp4", fileName)
        return reference.encode() to sealed.blob
    }

    private fun jpeg(width: Int, height: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            .compress(Bitmap.CompressFormat.JPEG, 80, it)
    }.toByteArray()

    private fun incomingFiles(): List<File> =
        File(context.cacheDir, "images/incoming").listFiles().orEmpty().toList() +
            File(context.cacheDir, "files/incoming").listFiles().orEmpty().toList()

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
