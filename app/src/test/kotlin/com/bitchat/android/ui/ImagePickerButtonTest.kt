package com.bitchat.android.ui

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import com.bitchat.android.ui.media.ImagePickerButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Photos belong to the conversation they were picked in, not to the one shown when they come back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ImagePickerButtonTest {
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

    private var launchedRequest: Int? = null
    private val pickers = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                launchedRequest = requestCode
            }
        }
    }

    /** Local JVM tests do not package app resources, so every label resolves to a placeholder. */
    private fun labelResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = "label"
        }
    }

    @Test
    fun `leaving the channel while photos are picked does not make them public`() {
        var channel by mutableStateOf<String?>("#synthetic")
        val picked = mutableListOf<Triple<String?, String?, List<Uri>>>()
        compose.setContent {
            CompositionLocalProvider(
                LocalResources provides labelResources(),
                LocalActivityResultRegistryOwner provides pickers
            ) {
                ImagePickerButton(
                    peerID = null,
                    channel = channel,
                    modifier = Modifier.testTag("camera"),
                    onImagesPicked = { peerID, toChannel, uris -> picked += Triple(peerID, toChannel, uris) },
                    onImageReady = { _, _, _ -> }
                )
            }
        }

        compose.onNodeWithTag("camera").performClick()
        compose.waitForIdle()
        val request = launchedRequest
        assertNotNull(request)
        // Back while the picker is open: the composer now belongs to the public chat.
        compose.runOnIdle { channel = null }
        compose.waitForIdle()
        val first = Uri.parse("content://synthetic/1")
        val second = Uri.parse("content://synthetic/2")
        compose.runOnIdle {
            val photos = ClipData.newRawUri("photos", first).apply { addItem(ClipData.Item(second)) }
            pickers.activityResultRegistry.dispatchResult(
                request!!, Activity.RESULT_OK, Intent().apply { clipData = photos }
            )
        }
        compose.waitForIdle()

        assertEquals(listOf(Triple(null, "#synthetic", listOf(first, second))), picked)
    }
}
