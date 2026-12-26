package com.bitchat.android.ui.placefeed

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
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
class AttachmentStripTest {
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

    private fun show(pills: Int) = compose.setContent {
        AttachmentStrip(Modifier.width(200.dp)) {
            repeat(pills) { Box(Modifier.size(90.dp, 32.dp).testTag("pill$it")) }
        }
    }

    @Test
    fun `the last of four photos can be scrolled into view`() {
        show(4)
        compose.onNodeWithTag("pill3").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `pills keep their full width when they overflow`() {
        show(4)
        repeat(4) { compose.onNodeWithTag("pill$it").assertWidthIsEqualTo(90.dp) }
    }
}
