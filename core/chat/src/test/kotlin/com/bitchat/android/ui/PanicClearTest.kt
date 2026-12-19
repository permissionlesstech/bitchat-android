package com.bitchat.android.ui

import android.app.Application
import com.bitchat.android.di.ChatSessionBuilderEntryPoint
import com.bitchat.android.di.ChatSessionComponent
import com.bitchat.android.di.ChatSessionComponentBuilder
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.scope.IdentityComponent
import com.bitchat.android.identity.scope.IdentityComponentBuilder
import com.bitchat.android.identity.scope.IdentityEnder
import com.bitchat.android.identity.scope.IdentityHolder
import com.bitchat.android.mesh.MeshDelegate
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.panic.PanicCleanup
import com.bitchat.android.panic.PanicMarker
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.panic.SandboxWipeRunner
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.panic.WipeResult
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.TestMeshStores
import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.lifecycle.RetainedLifecycle
import dagger.hilt.internal.GeneratedComponent
import java.io.File
import java.nio.file.Files
import java.util.Date
import java.util.Optional
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.never
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The order of a panic and how it ends, on recording fakes behind the real holders and the real
 * runner: every panic asks for the restart exactly once, last, with the marker still set and no
 * identity built after the one it ended. No key, relay or file of a device is touched; every value
 * is synthetic, and the sandbox wipe, the system-side cleanups and the restart are fakes. The fake
 * restart returns, which the real one never does, so a test can look at what the panic left.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PanicClearTest {

    private val application: Application = RuntimeEnvironment.getApplication()
    private val log = ArrayList<String>()

    /** Records each call as `name.method`. A call that returns a Boolean reports success. */
    private inline fun <reified T : Any> recorded(name: String): T =
        Mockito.mock(T::class.java) { invocation: InvocationOnMock ->
            log += "$name.${invocation.method.name}"
            if (invocation.method.returnType == Boolean::class.javaPrimitiveType) true
            else Mockito.RETURNS_DEFAULTS.answer(invocation)
        }

    private fun recordedMesh(name: String): MeshService {
        var held: MeshDelegate? = null
        val mesh = recorded<MeshService>(name)
        doAnswer { held }.whenever(mesh).delegate
        doAnswer {
            log += "$name.setDelegate(${if (it.getArgument<MeshDelegate?>(0) == null) "none" else "session"})"
            held = it.getArgument(0)
            Unit
        }.whenever(mesh).delegate = org.mockito.kotlin.anyOrNull()
        return mesh
    }

    /** What the wipe of the conversation database does; a test can hold it or fail it. */
    private var databaseWipe: suspend () -> Boolean = { true }

    /** One identity's objects. Built only when the holder builds that identity. */
    private inner class Identity(name: String) : IdentityComponent, GeneratedComponent, ChatSessionBuilderEntryPoint {
        val location = recorded<LocationChannelManager>("$name.location").also { location ->
            doAnswer {
                log += "$name.location.disableLocationServices(marker ${if (marker.pending) "set" else "unset"})"
                Unit
            }.whenever(location).disableLocationServices()
        }
        val mesh = recordedMesh("$name.mesh")
        val groups = recorded<GroupRuntime>("$name.groups")
        var store: AppStateStore = recorded<AppStateStore>("$name.store").also { store ->
            runBlocking {
                doSuspendableAnswer {
                    log += "$name.store.panicClearPrivateConversations"
                    databaseWipe()
                }.whenever(store).panicClearPrivateConversations()
            }
        }

        override fun chatSessionBuilder() = object : ChatSessionComponentBuilder {
            override fun build(): ChatSessionComponent = Session(this@Identity, "session${sessions.size}").also { sessions += it }
        }
    }

    private inner class Session(val identity: Identity, name: String) : ChatSessionComponent, GeneratedComponent {
        val messages = recorded<MessageManager>("$name.messages")
        val channels = recorded<ChannelManager>("$name.channels")
        val privateChats = recorded<PrivateChatManager>("$name.privateChats")
        val media = recorded<MediaSendingManager>("$name.media")
        val geohash = recorded<GeohashSession>("$name.geohash")
        val mesh = Mockito.mock(ChatSessionMesh::class.java).also {
            doReturn(identity.mesh).whenever(it).unified
        }
    }

    private val identities = ArrayList<Identity>()
    private val sessions = ArrayList<Session>()
    private var failedTeardownCleanups: List<String> = emptyList()
    private var teardownThrows = false
    private var sessionEndThrows = false
    private var readFails = false
    private var frameFails = false

    private val markerDir: File = Files.createTempDirectory("panic-marker").toFile()

    /** In a directory, so a test can make writing it fail by putting a file where the directory goes. */
    private val markerParent = File(markerDir, "no_backup")
    private val markerFile = File(markerParent, PanicMarker.NAME)
    private val marker = PanicMarker(markerFile)
    private val outcome = PanicOutcome(File(markerDir, PanicOutcome.NAME))

    /** Makes [PanicMarker.set] throw until [unblockMarker]. */
    private fun blockMarker() {
        markerParent.deleteRecursively()
        markerParent.writeText("synthetic file in the way")
    }

    private fun unblockMarker() {
        markerParent.delete()
    }

    /** What the sandbox wipe reports; a test can make it leave something. */
    private var wipeResult = WipeResult(leftovers = emptyList(), aliasesLeft = 0)
    private var onWipe: () -> Unit = {}
    private val sandboxWipe = SandboxWipeRunner {
        log += "sandbox wiped (marker ${if (marker.pending) "set" else "unset"})"
        onWipe()
        wipeResult
    }

    private inner class RecordedCleanup(override val name: String) : PanicCleanup {
        var result: () -> Boolean = { true }
        override fun run(): Boolean {
            log += "cleanup $name"
            return result()
        }
    }

    private val notificationsCleanup = RecordedCleanup("notifications")
    private val clipboardCleanup = RecordedCleanup("clipboard")

    private var restarts = 0
    private var identitiesAtRestart = -1
    private var reopenOnlyIfInFront: Boolean? = null
    private val restarter = ProcessRestarter { onlyIfInFront ->
        reopenOnlyIfInFront = onlyIfInFront
        log += "restart (marker ${if (marker.pending) "set" else "unset"})"
        identitiesAtRestart = identities.size
        restarts++
    }

    private val identityHolder = IdentityHolder(
        Provider {
            object : IdentityComponentBuilder {
                override fun build(): IdentityComponent =
                    Identity("identity${identities.size}").also { identities += it }
            }
        },
        IdentityEnder {
            log += "identity ended"
            check(!teardownThrows) { "synthetic teardown failure" }
            failedTeardownCleanups
        },
        marker,
    )

    private class FakeLifecycle : ActivityRetainedLifecycle {
        private val listeners = ArrayList<RetainedLifecycle.OnClearedListener>()
        override fun addOnClearedListener(listener: RetainedLifecycle.OnClearedListener) {
            listeners += listener
        }
        override fun removeOnClearedListener(listener: RetainedLifecycle.OnClearedListener) {
            listeners -= listener
        }
        fun clear() = listeners.toList().forEach { it.onCleared() }
    }

    private val lifecycle = FakeLifecycle()
    private val sessionHolder = ChatSessionHolder(identityHolder, lifecycle) {
        log += "session ended"
        check(!sessionEndThrows) { "synthetic session end failure" }
    }
    private val runner = PanicRunner()
    private val blankFrame = Mockito.mock(BlankFrame::class.java)

    private val identity get() = identityHolder.current as Identity
    private val session get() = sessionHolder.current as Session

    private val panic = PanicClear(
        context = application,
        runner = runner,
        identityHolder = identityHolder,
        sessionHolder = sessionHolder,
        blankFrame = blankFrame,
        marker = marker,
        outcome = outcome,
        sandboxWipe = sandboxWipe,
        cleanups = linkedSetOf(notificationsCleanup, clipboardCleanup),
        restarter = restarter,
        sessionMeshProvider = { session.mesh },
        messageManagerProvider = { session.messages },
        channelManagerProvider = { session.channels },
        privateChatManagerProvider = { session.privateChats },
        mediaSendingManagerProvider = { if (readFails) error("synthetic read failure") else session.media },
        geohashSessionProvider = { session.geohash },
        locationChannelManagerProvider = { identity.location },
        appStateStoreProvider = { identity.store },
        groupRuntimeProvider = { identity.groups },
        stageListener = Optional.empty(),
    )

    private val confirmedWipe = WipeResult(leftovers = emptyList(), aliasesLeft = 0)
    private val unconfirmedWipe = WipeResult(leftovers = listOf("files/synthetic"), aliasesLeft = 0)

    /** Every panic ends the same way, whatever happened on the way. */
    private fun assertRestartedOnceWithNoNewIdentity() {
        assertEquals("the restart is asked for exactly once", 1, restarts)
        assertEquals("the app is not brought back in front of someone who left it", true, reopenOnlyIfInFront)
        assertEquals("and last", "restart (marker set)", log.last())
        assertEquals("no identity is built in this process", 1, identitiesAtRestart)
        assertEquals(1, identities.size)
        assertEquals(1, sessions.size)
        assertTrue("the marker is left for the next process", marker.pending)
        assertThrows(IllegalStateException::class.java) { identityHolder.current }
        assertEquals(1, identities.size)
    }

    /** The main thread, on virtual time: a test moves the clock to let a bounded wait run out. */
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        runBlocking {
            doSuspendableAnswer {
                log += "frame"
                check(!frameFails) { "synthetic frame failure" }
            }.whenever(blankFrame).await()
        }
        // Starts as the app would be: a session on a first identity.
        session
        log.clear()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        markerDir.deleteRecursively()
    }

    @Test
    fun `a panic marks the Activity's saved state stale for the next launch`() {
        panic.run()

        // The system may have saved the Activity before the wipe and keep it past this process.
        assertTrue(StartupWipe.takeStaleSavedScreens(application))
    }

    @Test
    fun `steps keep the design's order and the restart comes last`() {
        panic.run()

        assertEquals(
            listOf(
                "identity0.location.disableLocationServices(marker set)",
                "session0.media.clearPendingPrivateMediaConsent",
                "identity0.groups.suspendForPanic",
                "session0.geohash.cancelSendsInFlight",
                "identity0.mesh.clearAllInternalData",
                "identity0.store.panicClearPrivateConversations",
                "identity0.store.clear",
                "session0.messages.clearAllMessages",
                "session0.channels.clearAllChannels",
                "session0.privateChats.clearAllPrivateChats",
                "frame",
                "session0.geohash.panicReleaseRelays",
                "identity0.mesh.setDelegate(none)",
                "identity0.mesh.stopServices",
                "session ended",
                "identity ended",
                "sandbox wiped (marker set)",
                "cleanup notifications",
                "cleanup clipboard",
                "restart (marker set)",
            ),
            log,
        )
    }

    @Test
    fun theMarkerIsSetBeforeAnyStage() {
        panic.run()

        assertEquals("identity0.location.disableLocationServices(marker set)", log.first())
        assertTrue(log.contains("sandbox wiped (marker set)"))
    }

    @Test
    fun admissionStopsAndTheScreenBlanksBeforeTheIdentityEnds() {
        panic.run()

        val before = listOf(
            "identity0.groups.suspendForPanic",
            "session0.geohash.cancelSendsInFlight",
            "identity0.mesh.clearAllInternalData",
            "identity0.store.panicClearPrivateConversations",
            "identity0.store.clear",
            "session0.messages.clearAllMessages",
            "session0.channels.clearAllChannels",
            "session0.privateChats.clearAllPrivateChats",
            "frame",
        ).map(log::indexOf)
        val sessionEnded = log.indexOf("session ended")
        val identityEnded = log.indexOf("identity ended")
        val wiped = log.indexOf("sandbox wiped (marker set)")
        assertTrue(before.all { it >= 0 })
        assertEquals("in that order", before.sorted(), before)
        assertTrue(before.last() < sessionEnded)
        assertTrue(sessionEnded < identityEnded)
        assertTrue("the wipe runs once no identity exists", identityEnded < wiped)
    }

    @Test
    fun aConfirmedWipeStillRestartsAndLeavesTheMarkerToTheNextProcess() {
        val oldSession = session

        panic.run()

        assertRestartedOnceWithNoNewIdentity()
        assertTrue("the marker is on disk, not only in memory", markerFile.exists())
        assertTrue("the data left the disk before the restart", log.indexOf("sandbox wiped (marker set)") < log.indexOf("restart (marker set)"))
        assertTrue("the system-side cleanups ran before the restart", log.indexOf("cleanup clipboard") < log.indexOf("restart (marker set)"))
        // Only the next process says how the panic ended.
        Mockito.verify(oldSession.messages, never()).addSystemMessage(any())
        assertNull("nothing failed that the next process cannot make up for", outcome.take())
        assertFalse(runner.isRunning)
    }

    @Test
    fun anUnconfirmedWipeRestartsTheSameWay() {
        wipeResult = unconfirmedWipe

        panic.run()

        assertRestartedOnceWithNoNewIdentity()
        assertTrue("the system-side cleanups still run before the restart", log.indexOf("cleanup clipboard") < log.indexOf("restart (marker set)"))
        assertNull("whether the wipe confirmed is for the next process to find", outcome.take())
    }

    @Test
    fun aKeystoreAliasLeftOverRestartsTheSameWay() {
        wipeResult = WipeResult(leftovers = emptyList(), aliasesLeft = 1)

        panic.run()

        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun aThrowingWipeRestartsTheSameWay() {
        onWipe = { error("synthetic wipe failure") }

        panic.run()

        assertRestartedOnceWithNoNewIdentity()
        assertTrue(log.contains("cleanup notifications"))
    }

    @Test
    fun aFailedTeardownCleanupDoesNotStopTheWipeOrTheRestart() {
        failedTeardownCleanups = listOf("SyntheticCleanup")

        panic.run()

        assertTrue("the wipe still ran", log.contains("sandbox wiped (marker set)"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun aTeardownThatThrowsDoesNotStopTheWipeOrTheRestart() {
        teardownThrows = true

        panic.run()

        assertTrue("the wipe still ran", log.contains("sandbox wiped (marker set)"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun aSessionThatCannotBeEndedDoesNotStopTheWipeOrTheRestart() {
        sessionEndThrows = true

        panic.run()

        assertTrue(log.indexOf("session ended") < log.indexOf("identity ended"))
        assertTrue(log.contains("sandbox wiped (marker set)"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun aFailedSystemCleanupIsKeptForTheNextProcessToReport() {
        notificationsCleanup.result = { false }

        panic.run()

        assertTrue("the other cleanups still run", log.contains("cleanup clipboard"))
        assertRestartedOnceWithNoNewIdentity()
        assertEquals("the outcome can no longer be a confirmation", false, outcome.take())
    }

    @Test
    fun aThrowingSystemCleanupIsKeptForTheNextProcessToReport() {
        notificationsCleanup.result = { error("synthetic cleanup failure") }

        panic.run()

        assertTrue(log.contains("cleanup clipboard"))
        assertRestartedOnceWithNoNewIdentity()
        assertEquals(false, outcome.take())
    }

    @Test
    fun `a stage that throws is passed over and the rest still run`() {
        val oldSession = session
        doAnswer { error("synthetic") }.whenever(identity.mesh).clearAllInternalData()
        doAnswer { error("synthetic") }.whenever(oldSession.messages).clearAllMessages()
        doAnswer { error("synthetic") }.whenever(oldSession.geohash).panicReleaseRelays()

        panic.run()

        assertTrue(log.contains("identity0.store.panicClearPrivateConversations"))
        assertTrue(log.contains("session0.channels.clearAllChannels"))
        assertTrue(log.contains("identity0.mesh.stopServices"))
        assertTrue(log.contains("sandbox wiped (marker set)"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun aFailedConversationClearStillWipesByLocation() {
        databaseWipe = { false }

        panic.run()

        assertTrue(log.contains("sandbox wiped (marker set)"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun `a throw while reading the old objects does not stop the wipe`() {
        readFails = true

        panic.run()

        assertTrue("the stages that can run still do", log.contains("identity0.store.panicClearPrivateConversations"))
        assertTrue(log.contains("sandbox wiped (marker set)"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun `a throw while blanking the screen does not stop the wipe`() {
        frameFails = true

        panic.run()

        assertTrue(log.contains("sandbox wiped (marker set)"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun aMarkerThatCannotBeWrittenStillWipesAndStillKeepsThisProcessFromBuilding() {
        blockMarker()

        panic.run()

        assertFalse("nothing reached the disk", markerFile.exists())
        assertTrue(log.contains("sandbox wiped (marker set)"))
        // The marker object the holder reads is pending from the first attempt on.
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun aMarkerThatFailedAtTheStartIsWrittenAgainBeforeTheRestart() {
        blockMarker()
        onWipe = ::unblockMarker

        panic.run()

        assertTrue("on disk, for the next process to find", markerFile.exists())
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun withNobodyLeftInTheAppThePanicStillWipesAndRestarts() {
        val hold = CompletableDeferred<Boolean>()
        databaseWipe = { hold.await() }

        panic.run()
        lifecycle.clear()
        hold.complete(true)

        assertTrue(log.contains("sandbox wiped (marker set)"))
        assertTrue(log.contains("cleanup clipboard"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun `the screen blanks before the identity ends`() {
        panic.run()

        val blanked = listOf("identity0.store.clear", "session0.messages.clearAllMessages", "session0.channels.clearAllChannels", "session0.privateChats.clearAllPrivateChats")
        val frame = log.indexOf("frame")
        assertTrue(blanked.all { log.indexOf(it) in 0 until frame })
        assertTrue(frame < log.indexOf("identity ended"))
    }

    // Relays must not come back before the process ends: the release leaves them offline
    // (NostrRelayManagerPanicReconnectRobolectricTest), and nothing in this process starts an
    // identity that would connect them again.
    @Test
    fun `relays are released before the identity ends and nothing reconnects them`() {
        panic.run()

        val released = log.indexOf("session0.geohash.panicReleaseRelays")
        assertTrue("released before the identity ends", released in 0 until log.indexOf("identity ended"))
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun `the mesh is stopped and detached before the identity ends`() {
        val oldMesh = identity.mesh
        panic.run()

        assertNull(oldMesh.delegate)
        assertTrue(log.indexOf("identity0.mesh.stopServices") < log.indexOf("identity ended"))
        assertFalse(log.any { it.endsWith(".startServices") || it.endsWith(".sendBroadcastAnnounce") })
    }

    @Test
    fun `a second call while running is ignored`() {
        val hold = CompletableDeferred<Boolean>()
        databaseWipe = { hold.await() }

        panic.run()
        panic.run()
        assertEquals(1, log.count { it.endsWith(".store.panicClearPrivateConversations") })
        assertTrue(panic.inProgress)
        assertEquals(0, restarts)

        hold.complete(true)
        assertEquals(1, log.count { it.endsWith(".store.panicClearPrivateConversations") })
        assertEquals(1, log.count { it.startsWith("sandbox wiped") })
        assertRestartedOnceWithNoNewIdentity()
    }

    // The conversation store has one writer thread. If it never answers, the panic must still
    // blank the screen, wipe the sandbox (which deletes that database by location) and restart.
    @Test
    fun `a conversation wipe that never answers does not hold the panic`() {
        databaseWipe = { awaitCancellation() }

        panic.run()
        assertEquals("it waits for the store first", 0, restarts)
        assertFalse(log.contains("frame"))

        mainDispatcher.scheduler.advanceTimeBy(panic.conversationWipeMaxWaitMs + 1)
        mainDispatcher.scheduler.runCurrent()

        assertTrue("the screen is blanked", log.contains("frame"))
        assertEquals(1, log.count { it.startsWith("sandbox wiped") })
        assertRestartedOnceWithNoNewIdentity()
    }

    @Test
    fun `a new holder appearing mid-wipe starts nothing on the ending identity and no second panic`() {
        val hold = CompletableDeferred<Boolean>()
        databaseWipe = { hold.await() }
        panic.run()
        val ended = ArrayList<ChatSessionComponent>()
        val reopened = ChatSessionHolder(identityHolder, FakeLifecycle()) { ended += it }

        val heldBack = reopened.current

        assertEquals("what it got is already over", listOf(heldBack), ended)
        assertFalse(runner.runOnce { error("a second panic ran") })

        hold.complete(true)

        assertEquals(1, restarts)
        assertEquals("nothing is built for it after the wipe either", heldBack, reopened.current)
        assertEquals(listOf(heldBack), ended)
        assertEquals(1, identities.size)
    }

    @Test
    fun `an in-flight message into the wiped store is refused`() {
        val real = TestMeshStores(application).appStateStore
        identity.store = real

        panic.run()

        assertFalse(real.addPrivateMessage("synthetic-peer", message("in-flight")))
        assertTrue(real.privateMessages.value.isEmpty())
    }

    @Test
    fun `the identity is marked ending from the start and stays so`() {
        val hold = CompletableDeferred<Boolean>()
        databaseWipe = { hold.await() }

        panic.run()
        assertTrue(identityHolder.ending.value)

        hold.complete(true)
        assertEquals(1, restarts)
        assertTrue("no identity follows in this process", identityHolder.ending.value)
    }

    // What the next process does with what the panic left, on the same marker and outcome.

    @Test
    fun `the next launch wipes again, clears the marker and records a confirmation`() {
        panic.run()
        var wipes = 0

        val launch = StartupWipe.finishPendingWipe(application, { wipes++; confirmedWipe }, marker)
        StartupWipe.replayCleanups(listOf(notificationsCleanup, clipboardCleanup), launch, outcome)

        assertTrue(launch.foundPending)
        assertEquals("the second wipe", 1, wipes)
        assertFalse(marker.pending)
        assertEquals(true, outcome.take())
        assertNull("said once", outcome.take())
    }

    @Test
    fun `the next launch does not report a confirmation after a cleanup the panic could not confirm`() {
        clipboardCleanup.result = { false }
        panic.run()
        clipboardCleanup.result = { true }

        val launch = StartupWipe.finishPendingWipe(application, { confirmedWipe }, marker)
        StartupWipe.replayCleanups(listOf(notificationsCleanup, clipboardCleanup), launch, outcome)

        assertFalse(marker.pending)
        assertEquals(false, outcome.take())
    }

    @Test
    fun `a next launch that cannot confirm its wipe keeps the marker and reports nothing`() {
        panic.run()

        val launch = StartupWipe.finishPendingWipe(application, { unconfirmedWipe }, marker)
        StartupWipe.replayCleanups(listOf(notificationsCleanup, clipboardCleanup), launch, outcome)

        assertTrue(marker.pending)
        assertNull(outcome.take())
        assertThrows(IllegalStateException::class.java) { identityHolder.current }
    }

    private fun message(id: String) = BitchatMessage(
        id = id,
        sender = "synthetic",
        content = "synthetic",
        timestamp = Date(),
        isPrivate = true,
    )
}
