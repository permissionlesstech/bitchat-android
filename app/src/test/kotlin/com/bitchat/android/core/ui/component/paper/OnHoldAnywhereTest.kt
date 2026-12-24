package com.bitchat.android.core.ui.component.paper

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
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
class OnHoldAnywhereTest {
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

    private val events = mutableListOf<String>()

    private fun setCardWithLink() = compose.setContent {
        Box(
            modifier = Modifier
                .size(200.dp)
                .testTag("card")
                .onHoldAnywhere("Menu") { events += "menu" }
                .clickable { events += "card" },
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(60.dp).testTag("link").clickable { events += "link" })
        }
    }

    @Test
    fun `holding a link opens the menu and not the link`() {
        setCardWithLink()
        compose.onNodeWithTag("link").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf("menu"), events)
    }

    @Test
    fun `taps still reach the link and the card`() {
        setCardWithLink()
        compose.onNodeWithTag("link").performTouchInput { click() }
        compose.onNodeWithTag("card").performTouchInput { click(topLeft) }
        compose.waitForIdle()
        assertEquals(listOf("link", "card"), events)
    }
}
