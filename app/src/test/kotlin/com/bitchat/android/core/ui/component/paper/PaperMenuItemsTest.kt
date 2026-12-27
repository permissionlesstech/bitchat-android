package com.bitchat.android.core.ui.component.paper

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperMenuItemsTest {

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
    fun aValueStandsBesideItsTitleAndBelowItWithLargeText() {
        var fontScale by mutableFloatStateOf(1f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                Column(Modifier.width(300.dp)) {
                    PaperMenuItems(
                        listOf(PaperMenuAction("24 hours", trailing = "until Wed 11:30 AM", isSelected = true) {})
                    )
                }
            }
        }
        fun title() = compose.onNodeWithText("24 hours", useUnmergedTree = true).getUnclippedBoundsInRoot()
        fun value() = compose.onNodeWithText("until Wed 11:30 AM", useUnmergedTree = true).getUnclippedBoundsInRoot()

        assertTrue("${title()} ${value()}", value().left >= title().right && value().top < title().bottom)
        val width = title().right - title().left

        compose.runOnIdle { fontScale = 2f }
        compose.waitForIdle()
        assertTrue("${title()} ${value()}", value().top >= title().bottom)
        assertTrue("${title()}", title().right - title().left > width * 1.4f)
        // Leaves the check its place at the end.
        assertTrue("${value()}", value().right <= 300.dp - 16.dp - 18.dp)
    }
}
