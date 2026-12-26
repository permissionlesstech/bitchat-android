package com.bitchat.android.core.ui.component.paper

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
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
class PaperToggleRowTest {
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

    private fun show(title: String, fontScale: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
            PaperToggleRow(
                title = title,
                checked = true,
                onCheckedChange = {},
                modifier = Modifier.width(240.dp),
                statusIndicator = { Box(Modifier.size(8.dp).testTag("dot")) },
            )
        }
    }

    @Test
    fun `a short title keeps the status dot beside it`() {
        show("Tor")
        compose.onNodeWithTag("dot", useUnmergedTree = true).assertWidthIsEqualTo(8.dp)
    }

    @Test
    fun `a long title leaves room for the status dot`() {
        show("Route every internet connection through the onion network")
        compose.onNodeWithTag("dot", useUnmergedTree = true).assertWidthIsEqualTo(8.dp)
    }

    @Test
    fun `large fonts leave room for the status dot`() {
        show("Route through the onion network", fontScale = 2f)
        compose.onNodeWithTag("dot", useUnmergedTree = true).assertWidthIsEqualTo(8.dp)
    }

    @Test
    fun `an unbroken title leaves room for the status dot`() {
        show("Onionroutingforeveryinternetconnection")
        compose.onNodeWithTag("dot", useUnmergedTree = true).assertWidthIsEqualTo(8.dp)
    }
}
