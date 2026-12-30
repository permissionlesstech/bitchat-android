package com.bitchat.android.ui

import com.bitchat.android.ui.chat.ConversationScaffold
import com.bitchat.android.ui.chat.EmptyConversation
import com.bitchat.android.ui.message.MessagesList
import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.mesh.MeshService
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConversationScaffoldTest {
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

    @Test
    fun `the button back to the newest message is on the left in right-to-left languages`() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                ConversationScaffold(
                    topContentPadding = 0.dp,
                    composer = {},
                    messages = { Box(Modifier.fillMaxSize()) },
                    scrollToBottom = { Box(Modifier.size(40.dp).testTag("newest")) }
                )
            }
        }

        assertEquals(16f, compose.onNodeWithTag("newest").getUnclippedBoundsInRoot().left.value, 1f)
    }

    @Test
    fun `what an empty conversation offers can be tapped and read out`() {
        var taps = 0
        val meshService = mock<MeshService> { on { myPeerID } doReturn "0000000000000000" }
        compose.setContent {
            ConversationScaffold(
                topContentPadding = 0.dp,
                composer = {},
                // The list fills the screen even without a message in it.
                messages = { padding ->
                    EmptyConversation(
                        title = "nobody",
                        contentPadding = padding,
                        action = { Box(Modifier.size(80.dp).testTag("next").clickable { taps++ }) }
                    ) {}
                    MessagesList(
                        timeline = emptyList(),
                        currentUserNickname = "me",
                        meshService = meshService,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            )
        }
        compose.waitForIdle()

        compose.onNodeWithTag("next").performTouchInput { click() }

        assertEquals(1, taps)
    }
}
