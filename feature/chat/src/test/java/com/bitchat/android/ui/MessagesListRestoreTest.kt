package com.bitchat.android.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import java.util.Date
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The message list comes back where the reader left it after another screen covered it.
 *
 * A full-screen destination removes the chat screen from composition; navigation keeps its
 * saveable state and restores it on the way back. The list is hosted here the same way: under a
 * saveable state holder, removed and composed again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MessagesListRestoreTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(compose)

    private val meshService = mock<MeshService> { on { myPeerID } doReturn "0000000000000000" }
    private var messages by mutableStateOf(List(TimelineSize) { msg(it) })
    private var covered by mutableStateOf(false)
    private var force by mutableStateOf(false)
    private var scrolledUp: Boolean? = null

    private fun setContent() {
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            if (!covered) {
                holder.SaveableStateProvider("chat") {
                    MessagesList(
                        messages = messages,
                        currentUserNickname = "me",
                        meshService = meshService,
                        spamFlagged = MutableStateFlow(emptyMap()),
                        modifier = Modifier.size(360.dp, 640.dp),
                        conversationKey = "geo:test",
                        forceScrollToBottom = force,
                        onScrolledUpChanged = { scrolledUp = it }
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun coverAndReturn() {
        covered = true
        compose.waitForIdle()
        scrolledUp = null
        covered = false
        compose.waitForIdle()
    }

    private fun scrollToOldest() {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(TimelineSize - 1)
        compose.waitForIdle()
        compose.onNodeWithText(body(0), substring = true).assertIsDisplayed()
    }

    @Test
    fun `a first open starts at the newest message`() {
        setContent()

        compose.onNodeWithText(body(TimelineSize - 1), substring = true).assertIsDisplayed()
        assertFalse(scrolledUp ?: true)
    }

    @Test
    fun `a reader who scrolled up finds the same messages after another screen covered the list`() {
        setContent()
        scrollToOldest()

        coverAndReturn()

        compose.onNodeWithText(body(0), substring = true).assertIsDisplayed()
        compose.onNodeWithText(body(TimelineSize - 1), substring = true).assertDoesNotExist()
        assertTrue("the jump-to-latest affordance was lost", scrolledUp ?: false)
    }

    @Test
    fun `a restored reader who scrolled up is not pulled down by an arrival`() {
        setContent()
        scrollToOldest()
        coverAndReturn()

        messages = messages + msg(TimelineSize)
        compose.waitForIdle()

        compose.onNodeWithText(body(0), substring = true).assertIsDisplayed()
        assertTrue(scrolledUp ?: false)
    }

    @Test
    fun `a reader restored at the latest message still follows arrivals`() {
        setContent()
        coverAndReturn()

        repeat(3) {
            messages = messages + msg(TimelineSize + it)
            compose.waitForIdle()
        }

        compose.onNodeWithText(body(TimelineSize + 2), substring = true).assertIsDisplayed()
        assertFalse(scrolledUp ?: true)
    }

    @Test
    fun `an explicit request scrolls a restored reader to the latest message`() {
        setContent()
        scrollToOldest()
        coverAndReturn()

        force = !force
        compose.waitForIdle()

        compose.onNodeWithText(body(TimelineSize - 1), substring = true).assertIsDisplayed()
        assertFalse(scrolledUp ?: true)
    }

    @Test
    fun `an explicit request works on a list that was empty when it was first shown`() {
        val loaded = messages
        messages = emptyList()
        setContent()
        messages = loaded
        compose.waitForIdle()
        scrollToOldest()

        force = !force
        compose.waitForIdle()

        compose.onNodeWithText(body(TimelineSize - 1), substring = true).assertIsDisplayed()
    }

    @Test
    fun `a request made before the list was covered is not repeated on the way back`() {
        setContent()
        force = !force
        compose.waitForIdle()
        scrollToOldest()

        coverAndReturn()

        compose.onNodeWithText(body(0), substring = true).assertIsDisplayed()
    }

    private fun msg(index: Int) = BitchatMessage(
        id = "m$index",
        sender = "alice",
        content = body(index),
        timestamp = Date(index * 1_000L),
    )

    private fun body(index: Int) = "synthetic message $index end"

    private companion object {
        const val TimelineSize = 40
    }
}
