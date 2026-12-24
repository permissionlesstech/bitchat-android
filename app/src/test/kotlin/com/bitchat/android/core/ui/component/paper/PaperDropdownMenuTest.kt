package com.bitchat.android.core.ui.component.paper

import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Popups title their window with a string, and unit tests run without the app's resources. */
class StringlessActivity : ComponentActivity() {
    private val stubbed by lazy {
        val real = super.getResources()
        @Suppress("DEPRECATION")
        object : Resources(real.assets, real.displayMetrics, real.configuration) {
            override fun getText(id: Int): CharSequence =
                try { super.getText(id) } catch (_: NotFoundException) { "synthetic" }
        }
    }

    override fun getResources(): Resources = stubbed
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PaperDropdownMenuTest {
    private val compose = createAndroidComposeRule<StringlessActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, StringlessActivity::class.java))
            }
        })
        .around(compose)

    @Test
    fun `an open menu does not take the keyboard from the screen behind it`() {
        lateinit var menu: View
        compose.setContent {
            PaperDropdownMenu(expanded = true, onDismissRequest = {}) {
                menu = LocalView.current
                Text("synthetic")
            }
        }
        compose.runOnIdle {
            val flags = (menu.rootView.layoutParams as WindowManager.LayoutParams).flags
            assertFalse(WindowManager.LayoutParams.mayUseInputMethod(flags))
            // Still focusable, so that the back gesture closes the menu and not the screen.
            assertEquals(0, flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
    }
}
