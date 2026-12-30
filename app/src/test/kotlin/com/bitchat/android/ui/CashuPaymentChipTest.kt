package com.bitchat.android.ui

import com.bitchat.android.ui.message.CashuPaymentChip
import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import java.util.Base64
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CashuPaymentChipTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(composeRule)

    /** Local JVM tests do not package app resources, so every label resolves to a placeholder. */
    private fun labelResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = when (id) {
                R.string.clear -> "Clear"
                R.string.cashu_redeem_wallet -> "Redeem in wallet"
                R.string.cashu_ticket_label -> "ecash"
                else -> "label"
            }
        }
    }

    private fun setContent(content: @Composable () -> Unit) = composeRule.setContent {
        CompositionLocalProvider(LocalResources provides labelResources(), content = content)
    }

    private val spoofedHost = "mint.trusted.example." + "a".repeat(28) + ".attacker.example"
    private val token = "cashuA" + Base64.getUrlEncoder().withoutPadding().encodeToString(
        """{"token":[{"mint":"https://$spoofedHost","proofs":[{"amount":500}]}],"unit":"sat"}"""
            .toByteArray()
    )

    @Test
    fun `a ticket cuts off the start of a long mint name and describes it in full`() {
        setContent { CashuPaymentChip(token) }

        composeRule.onNodeWithText(spoofedHost, useUnmergedTree = true).assertLosesItsStart()
        composeRule.onNodeWithContentDescription(spoofedHost, substring = true).assertIsDisplayed()
    }

    @Test
    fun `the composer keeps the amount and the clear button next to a long mint name`() {
        setContent {
            Box(Modifier.width(280.dp)) {
                CashuPaymentChip(token, showActions = false, onClear = {})
            }
        }

        composeRule.onNodeWithText(spoofedHost, useUnmergedTree = true).assertLosesItsStart()
        composeRule.onNodeWithText("₿500", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Clear", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(14.dp)
    }

    private fun SemanticsNodeInteraction.assertLosesItsStart() {
        assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertEquals(1, layout.lineCount)
        assertEquals(true, layout.isLineEllipsized(0))
        assertEquals(TextOverflow.StartEllipsis, layout.layoutInput.overflow)
    }
}
