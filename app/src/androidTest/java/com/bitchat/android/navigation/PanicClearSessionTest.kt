package com.bitchat.android.navigation

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.di.ChatIdentityEntryPoint
import com.bitchat.android.di.ChatSessionLifetimeEntryPoint
import com.bitchat.android.identity.scope.IdentityLifetimeEntryPoint
import com.bitchat.android.identity.scope.entryPoint
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.panic.PanicRestart
import com.bitchat.android.testhook.ChatSessionTestAccess
import com.bitchat.android.testhook.MeshTestAccess
import com.bitchat.android.testhook.TestHookDependencies
import com.bitchat.android.ui.entryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.isActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A panic ends the identity and the session, builds no new ones and asks for a restart; the launch
 * that follows starts on a new identity. The restart itself is stood in for ([PanicRestart]).
 *
 * Wipes the app's data, which the clean emulator is for.
 */
@RunWith(AndroidJUnit4::class)
class PanicClearSessionTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    companion object {
        private const val PEER = "0123456789abcdef"

        @JvmStatic
        @BeforeClass
        fun completeOnboarding() = OnboardedApp.prepare()
    }

    private fun graph() = MeshTestAccess.of(rule.activity.applicationContext)

    private fun session() = ChatSessionTestAccess.of(rule.activity)

    private val restart = PanicRestart()

    @Before
    fun setUp() = restart.install()

    @After
    fun tearDown() = restart.uninstall()

    /** Runs a panic up to the restart it asks for, and through what stands in for the next launch. */
    private fun panicToTheRestart() {
        val before = restart.requests
        rule.runOnUiThread { session().panicClear().run() }
        rule.waitUntil(timeoutMillis = 15_000) { restart.requests > before && !session().panicClear().inProgress }
        assertEquals("one restart for one panic", before + 1, restart.requests)
    }

    /** The Activity the next process would open: a new one, with no state saved before the panic. */
    private fun openTheAppAgain() {
        rule.activityRule.scenario.recreate()
        rule.awaitChat()
    }

    @Test
    fun aPanicEndsTheIdentityAndTheSessionAndBuildsNoneBeforeTheRestart() {
        rule.awaitChat()
        val graph = graph()
        val store = graph.appStateStore()
        val mesh = sessionMesh()
        val identityScope = graph.identityHolder().entryPoint<IdentityLifetimeEntryPoint>().scope()
        val sessionScope = sessionHolder().entryPoint<ChatSessionLifetimeEntryPoint>().scope()
        val completed = rule.activity.getString(R.string.system_panic_completed)
        var identityScopeActive = true
        var sessionScopeActive = true
        var delegateAtRestart: Any? = "unread"
        var admitted = true
        restart.atRestart = {
            identityScopeActive = identityScope.isActive
            sessionScopeActive = sessionScope.isActive
            delegateAtRestart = mesh.delegate
            // The wiped store's gate stays closed.
            admitted = store.addPrivateMessage(
                "synthetic-peer",
                com.bitchat.android.model.BitchatMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    sender = "synthetic",
                    content = "synthetic",
                    timestamp = java.util.Date(),
                    isPrivate = true,
                ),
            )
        }

        panicToTheRestart()

        val left = restart.left!!
        assertTrue(left.markerPending)
        assertTrue(left.identityEnding)
        assertFalse("no identity is built in the process a panic ran in", left.anIdentityCouldBeBuilt)
        assertFalse(identityScopeActive)
        assertFalse(sessionScopeActive)
        assertNull("the stopped mesh reports to nobody", delegateAtRestart)
        assertFalse(admitted)
        assertTrue(store.privateMessages.value.isEmpty())
        assertTrue("only the next process says how the panic ended", store.publicMessages.value.none { it.content == completed })
    }

    @Test
    fun aPanicAsksForTheRestartWhileTheAppIsStillInFront() {
        rule.awaitChat()
        val activity = rule.activity
        var finishing = true
        var state: Lifecycle.State? = null
        restart.atRestart = {
            finishing = activity.isFinishing
            state = activity.lifecycle.currentState
        }

        panicToTheRestart()

        // The relaunch is asked for from a resumed Activity, which the system allows.
        assertFalse(finishing)
        assertEquals(Lifecycle.State.RESUMED, state)
    }

    @Test
    fun theLaunchAfterAPanicStartsOnANewIdentityAndSaysTheWipeCompleted() {
        rule.awaitChat()
        val graph = graph()
        val identity = graph.identityHolder().current
        val store = graph.appStateStore()
        val before = sessionMesh()

        panicToTheRestart()
        assertTrue(restart.nextLaunch!!.foundPending)
        assertTrue(restart.nextLaunch!!.markerClear)
        openTheAppAgain()

        assertNotSame(identity, graph.identityHolder().current)
        assertNotSame(store, graph.appStateStore())
        val after = sessionMesh()
        assertNotSame(before, after)
        assertNotEquals(before.myPeerID, after.myPeerID)
        assertEquals(listOf<Any>(ChatRoute), rule.backStack())
        val completed = rule.activity.getString(R.string.system_panic_completed)
        rule.waitUntil(timeoutMillis = 10_000) {
            var shown = false
            rule.runOnUiThread { shown = session().chatState().messages.value.any { it.content == completed } }
            shown
        }
        assertTrue(store.publicMessages.value.none { it.content == completed })
    }

    @Test
    fun aSecondPanicAfterTheNextLaunchEndsTheSameWay() {
        rule.awaitChat()
        panicToTheRestart()
        openTheAppAgain()
        val secondStore = graph().appStateStore()
        var secondBuilds = true
        restart.atRestart = { secondBuilds = restart.left!!.anIdentityCouldBeBuilt }

        panicToTheRestart()

        assertEquals(2, restart.requests)
        assertFalse(secondBuilds)
        openTheAppAgain()
        assertNotSame(secondStore, graph().appStateStore())
    }

    /** The draft is saved as it is typed, so it has to go from storage as well as from the screen. */
    @Test
    fun aDraftHoldingPrivateTextDoesNotSurviveThePanic() {
        rule.awaitChat()
        val draft = "synthetic private draft"
        rule.runOnUiThread { rule.activity.navigator.openPrivateChat(PEER) }
        rule.waitUntil(timeoutMillis = 5_000) { rule.topOfStack() == PrivateChatRoute(PEER) }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and hasText("")).performTextInput(draft)
        rule.waitUntil(timeoutMillis = 5_000) { drafts().isNotEmpty() }

        panicToTheRestart()
        openTheAppAgain()

        assertEquals(emptyMap<String, String>(), drafts())
        assertTrue(rule.onAllNodes(hasText(draft)).fetchSemanticsNodes().isEmpty())
        rule.onNode(hasSetTextAction() and hasText("")).assertExists()

        // Opening that conversation again finds nothing either.
        rule.runOnUiThread { rule.activity.navigator.openPrivateChat(PEER) }
        rule.waitUntil(timeoutMillis = 5_000) { rule.topOfStack() == PrivateChatRoute(PEER) }
        rule.waitForIdle()
        assertTrue(rule.onAllNodes(hasText(draft)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theMeshReportsToTheSessionOnceTheAppHasStarted() {
        rule.awaitChat()

        val mesh = meshServiceHolder().getUnifiedOrCreate(rule.activity.applicationContext)
        rule.waitUntil(timeoutMillis = 5_000) { mesh.delegate === rule.activity.chatMeshDelegate.get() }
    }

    private fun drafts(): Map<String, String> =
        graph().identityHolder().entryPoint<ChatIdentityEntryPoint>().conversationListPreferences().drafts.value

    private fun sessionHolder(): com.bitchat.android.ui.ChatSessionHolder {
        lateinit var holder: com.bitchat.android.ui.ChatSessionHolder
        rule.runOnUiThread { holder = session().chatSessionHolder() }
        return holder
    }

    /** The graph's holder, the one the session and the foreground service use. */
    private fun meshServiceHolder() = EntryPointAccessors.fromApplication(
        rule.activity.applicationContext,
        TestHookDependencies::class.java,
    ).meshServiceHolder()

    private fun sessionMesh(): MeshService {
        lateinit var mesh: MeshService
        rule.runOnUiThread { mesh = session().sessionMesh().unified }
        return mesh
    }
}
