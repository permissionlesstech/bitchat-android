package com.bitchat.android.ui.notices

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.bitchat.android.language.EnglishResources
import com.bitchat.android.notices.Notice
import com.bitchat.android.notices.NoticeDraft
import com.bitchat.android.notices.NoticesState
import com.bitchat.android.notices.fingerprint
import com.bitchat.android.notices.notice
import com.bitchat.android.notices.post
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoticesPageTest {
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

    private val draft = NoticeDraft()
    private val events = mutableListOf<String>()

    private fun setContent(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(
            LocalResources provides EnglishResources(RuntimeEnvironment.getApplication().resources),
            content = content
        )
    }

    private fun showPage(vararg notices: Notice) = setContent {
        NoticesPage(
            state = NoticesState(notices.toList()),
            draft = draft,
            error = null,
            onDismissError = {},
            onPost = { events += "post" },
            onHide = {},
            onDelete = {},
            onBlock = {},
            onClose = {}
        )
    }

    private fun assertMissing(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().let {
        assertTrue("$text is shown", it.isEmpty())
    }

    /** The rows of the menu. Read directly, because a popup needs resources that JVM tests lack. */
    private fun menuOf(notice: Notice): List<String> {
        var titles = emptyList<String>()
        val actions = NoticeActions(onCopy = {}, onHide = {}, onDelete = {}, onBlock = {})
        setContent { titles = notice.menuActions(notice.authorName(), actions).map { it.title } }
        compose.waitForIdle()
        return titles
    }

    @Test
    fun `a stranger's notice can be hidden but not blocked`() =
        assertEquals(listOf("Copy text", "Hide on this phone"), menuOf(notice(post(1))))

    @Test
    fun `someone we know can be blocked`() = assertEquals(
        listOf("Copy text", "Hide on this phone", "Block alice"),
        menuOf(notice(post(1), authorFingerprint = fingerprint(2)))
    )

    @Test
    fun `our own notice can be deleted`() =
        assertEquals(listOf("Copy text", "Delete"), menuOf(notice(post(1), isOwn = true, isNew = false)))

    @Test
    fun `writing the sixth notice says that the oldest one goes`() {
        showPage(*Array(5) { notice(post(it, author = 1), isOwn = true, isNew = false) })
        assertMissing("This will replace your oldest notice.")

        compose.onNode(hasSetTextAction()).performTextInput("Water at gate 3")
        compose.onNodeWithText("Urgent").performClick()
        compose.onNodeWithText("Urgent").assertIsOn()
        compose.onNodeWithText("This will replace your oldest notice.").assertIsDisplayed()

        compose.onNodeWithContentDescription("Post").performClick()
        assertEquals(listOf("post"), events)
        assertTrue(draft.isUrgent)
    }

    @Test
    fun `an empty board says so`() {
        showPage()

        compose.onNodeWithText("No notices yet").assertIsDisplayed()
    }

    @Test
    fun `the strip shows the first new notice, how many there are, and opens them`() {
        setContent {
            NoticeStrip(
                new = listOf(notice(post(1, content = "Water at gate 3", isUrgent = true)), notice(post(2))),
                onOpen = { events += "open" }
            )
        }

        compose.onNodeWithText("alice: Water at gate 3", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Urgent", substring = true).assertIsDisplayed()
        compose.onNodeWithText("2", substring = true).assertIsDisplayed().performClick()
        assertEquals(listOf("open"), events)
    }
}
