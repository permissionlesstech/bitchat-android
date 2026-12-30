package com.bitchat.android.ui.miniapps

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.bitchat.android.miniapps.MiniAppPackage
import com.bitchat.android.miniapps.PinnedMiniApp
import com.bitchat.android.ui.EnglishResources
import com.bitchat.android.ui.theme.BitchatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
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
class PinnedMiniAppBarTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(compose)

    private fun app(name: String) = PinnedMiniApp(
        requireNotNull(MiniAppPackage.ofHtml("<!doctype html><title>$name</title>".toByteArray())).invite(ByteArray(16)).encode(),
        host = null,
        openedAtMs = 1
    )

    private val chess = app("Chess")
    private var pinned by mutableStateOf<PinnedMiniApp?>(chess)
    private val opened = mutableStateListOf<PinnedMiniApp>()

    @Before
    fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalResources provides EnglishResources(LocalResources.current)) {
                BitchatTheme {
                    PinnedMiniAppBar(pinned, onOpen = { opened += it }, onClose = { pinned = null }, onUndo = { pinned = it })
                }
            }
        }
        settle()
    }

    private fun settle(ms: Long = 1_000) = compose.mainClock.advanceTimeBy(ms)

    private fun close() {
        compose.onNodeWithContentDescription("Close").performClick()
        settle()
    }

    @Test
    fun `a tap on the card or its button opens the app`() {
        compose.onNodeWithContentDescription("Chess", substring = true).performClick()
        assertEquals(listOf(chess), opened.toList())
    }

    @Test
    fun `the cross only closes the app, and Undo brings it back`() {
        close()
        assertNull(pinned)
        assertEquals(emptyList<PinnedMiniApp>(), opened.toList())
        compose.onNodeWithText("Chess closed").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        settle()
        assertEquals(chess, pinned)
        compose.onNodeWithText("Chess closed").assertDoesNotExist()
        compose.onNodeWithContentDescription("Chess", substring = true).assertIsDisplayed()
    }

    @Test
    fun `the offer to undo ends by itself`() {
        close()
        settle(8_000)
        compose.onNodeWithText("Undo").assertIsDisplayed()
        settle(3_000)
        compose.onNodeWithText("Undo").assertDoesNotExist()
        assertNull(pinned)
    }

    @Test
    fun `an app that is opened takes the place of the offer`() {
        close()
        pinned = app("Doodle")
        Snapshot.sendApplyNotifications()
        settle()
        compose.onNodeWithText("Undo").assertDoesNotExist()
        compose.onNodeWithContentDescription("Doodle", substring = true).assertIsDisplayed()
    }
}
