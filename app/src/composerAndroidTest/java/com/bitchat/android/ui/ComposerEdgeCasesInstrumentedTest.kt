package com.bitchat.android.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.testhook.ChatSessionTestAccess
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import com.bitchat.android.panic.PanicRestart
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ConversationRepository
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.Rule
import org.junit.Test

class ComposerEdgeCasesInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    // A panic ends in a restart, which a device test cannot follow. This stands in for it: the
    // Activity is finished at the restart request, and the test opens the app again.
    private val restart = PanicRestart()
    @Before fun installRestart() = restart.install()
    @After fun uninstallRestart() = restart.uninstall()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val editor = hasSetTextAction() and SemanticsMatcher.expectValue(SemanticsProperties.ImeAction, ImeAction.Send)
    private fun field() = compose.onNode(editor)
    private fun session() = ChatSessionTestAccess.of(PanicRestart.resumedActivity())
    private fun store() = session().panicClear().appStateStore
    private fun state() = session().chatState()
    private fun start() {
        compose.waitUntil(30_000) { compose.onAllNodes(editor).fetchSemanticsNodes().size == 1 }
        field().assertTextEquals("")
    }
    private fun openConfirmation() {
        compose.mainClock.autoAdvance = false
        try { repeat(3) { compose.onNodeWithContentDescription(context.getString(R.string.cd_open_about)).performClick() } }
        finally { compose.mainClock.autoAdvance = true }
        compose.onNodeWithText(context.getString(R.string.panic_confirm_title)).assertIsDisplayed()
    }
    private fun confirmAndWait() {
        val prior = store().publicMessages.value.map { it.id }.toSet()
        compose.onNodeWithText(context.getString(R.string.panic_confirm_action)).performClick()
        restart.awaitAndOpenTheAppAgain()
        compose.waitUntil(30_000) {
            store().publicMessages.value.any {
                it.id !in prior && it.content == context.getString(R.string.system_panic_completed)
            }
        }
    }
    @Test fun backPreservesMultilineUnicodeAndSelectedTextThenWipeClears() {
        start()
        val draft = "SYNTHETIC\n雪🙂 é\nline two"
        field().performTextInput(draft)
        field().performTextInputSelection(TextRange(2, 7))
        openConfirmation()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        field().assertTextEquals(draft)
        field().assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(2, 7)))
        openConfirmation(); confirmAndWait()
        field().assertTextEquals("")
        field().assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange.Zero))
        field().performTextInput("SYNTHETIC_FRESH")
        field().assertTextEquals("SYNTHETIC_FRESH")
    }
    @Test fun emptyAndRepeatedWipesPreserveFreshTyping() {
        start(); openConfirmation(); confirmAndWait(); field().assertTextEquals("")
        field().performTextInput("SYNTHETIC_SECOND")
        openConfirmation(); confirmAndWait(); field().assertTextEquals("")
        field().performTextInput("SYNTHETIC_AFTER_SECOND")
        field().assertTextEquals("SYNTHETIC_AFTER_SECOND")
    }
    @Test fun confirmedWipeDismissesCommandSuggestions() {
        start(); field().performTextInput("/w")
        val vm = state()
        compose.waitUntil(5_000) { vm.showCommandSuggestions.value && vm.commandSuggestions.value.isNotEmpty() }
        val command = vm.commandSuggestions.value.first().command
        compose.onNode(hasText(command) and !hasSetTextAction(), useUnmergedTree = true).assertIsDisplayed()
        openConfirmation(); confirmAndWait()
        field().assertTextEquals("")
        assertFalse("pre-wipe command suggestion popup must be dismissed", vm.showCommandSuggestions.value)
        compose.onNode(hasText(command) and !hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()
        field().performTextInput("/w")
        // The wipe ended that session; suggestions now come from the new one.
        val fresh = state()
        compose.waitUntil(5_000) { fresh.showCommandSuggestions.value }
        compose.onNode(hasText(command) and !hasSetTextAction(), useUnmergedTree = true).assertIsDisplayed()
    }
    private fun seedMention(nickname: String = "SyntheticMentionPeer"): com.bitchat.android.ui.ChatState {
        val session = session()
        val vm = session.chatState()
        compose.runOnIdle {
            val mesh = session.sessionMesh().unified
            session.sessionMesh().replace(object : MeshService by mesh {
                override fun getPeerNicknames() = mesh.getPeerNicknames() + ("aaaabbbbccccdddd" to nickname)
            })
            assertEquals(nickname, session.sessionMesh().unified.getPeerNicknames()["aaaabbbbccccdddd"])
        }
        field().performTextInput("@" + nickname.dropLast(4))
        compose.waitUntil(5_000) { vm.showMentionSuggestions.value }
        compose.onNodeWithText(nickname, substring = true).assertIsDisplayed()
        return vm
    }
    @Test fun confirmedWipeDismissesMentionSuggestions() {
        start(); val vm = seedMention()
        openConfirmation(); confirmAndWait(); field().assertTextEquals("")
        assertFalse("synthetic peer must be removed from fresh mesh", session().sessionMesh().unified.getPeerNicknames().containsKey("aaaabbbbccccdddd"))
        compose.onNodeWithText("SyntheticMentionPeer", substring = true).assertDoesNotExist()
        assertFalse("pre-wipe mention suggestion popup must be dismissed", vm.showMentionSuggestions.value)
        seedMention("FreshSyntheticPeer")
        compose.onNodeWithText("FreshSyntheticPeer", substring = true).performClick()
        field().assertTextEquals("@FreshSyntheticPeer ")
    }
    @Test fun exitingMentionRowsCannotRefillInput() {
        start()
        // Exercise a captured callback before any redraw, separately from pointer timing.
        val vm = seedMention()
        val staleAction = compose.onNodeWithText("SyntheticMentionPeer", substring = true)
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        openConfirmation()
        val confirmAction = compose.onNodeWithText(context.getString(R.string.panic_confirm_action))
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        // The wipe is held at the conversation store, so the panic's process is still there to
        // show what the stale callback did to the editor.
        val store = store()
        val repositoryField = AppStateStore::class.java.getDeclaredField("conversationRepository").apply { isAccessible = true }
        val original = repositoryField.get(store)
        val executor = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute(block)
        }
        val database = "synthetic-composer-stale-row-store.db"
        val held = ConversationRepository(context, dispatcher, database)
        executor.execute { entered.countDown(); check(release.await(60, TimeUnit.SECONDS)) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        try {
            repositoryField.set(store, held)
            compose.runOnUiThread {
                assertTrue(confirmAction())
                assertFalse(vm.showMentionSuggestions.value)
                assertTrue(staleAction())
            }
            compose.waitForIdle()
            field().assertTextEquals("")
        } finally {
            release.countDown()
            restart.awaitAndOpenTheAppAgain()
            repositoryField.set(store, original)
            held.closeForTest()
            executor.shutdown()
            context.deleteDatabase(database)
        }
        // Opened again, the app shows neither the row nor any text it could have put back.
        field().assertTextEquals("")
        compose.onNodeWithText("SyntheticMentionPeer", substring = true).assertDoesNotExist()
    }
}
