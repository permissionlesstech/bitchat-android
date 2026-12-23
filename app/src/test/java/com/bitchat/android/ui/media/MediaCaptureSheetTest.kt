package com.bitchat.android.ui.media

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import com.bitchat.android.R
import java.io.File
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MediaCaptureSheetTest {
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

    /** Local JVM tests do not package app resources, so every label stands for its ID. */
    private fun label(id: Int) = "text $id"

    @Composable
    private fun Sheet(
        channel: String?,
        canSendVideo: Boolean = true,
        onImageReady: (String?, String?, String) -> Unit = { _, _, _ -> }
    ) {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        val resources = object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = label(id)
        }
        CompositionLocalProvider(
            LocalResources provides resources,
            LocalActivityResultRegistryOwner provides pickers
        ) {
            MediaCaptureSheet(
                openedForPeer = null,
                openedForChannel = channel,
                videoActions = VideoComposerActions(
                    canSendVideo = { _, _ -> canSendVideo },
                    createLiveTarget = { _, _ -> null },
                    onLiveFinished = { _, _, _ -> },
                    onVideoReady = { _, _, _ -> }
                ),
                startInCamera = false,
                onImageReady = onImageReady,
                onClose = {}
            )
        }
    }

    @Test
    fun `leaving the channel before a photo is sent does not make it public`() {
        var channel by mutableStateOf<String?>("#synthetic")
        val sent = mutableListOf<Pair<String?, String?>>()
        compose.setContent {
            Sheet(channel = channel, onImageReady = { peer, toChannel, _ -> sent += peer to toChannel })
        }
        val photo = File.createTempFile("synthetic", ".jpg").apply {
            outputStream().use {
                Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
            }
        }

        compose.onNodeWithText(label(R.string.media_tray_gallery)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        val request = launchedRequest
        assertNotNull(request)
        compose.runOnIdle {
            pickers.activityResultRegistry.dispatchResult(
                request!!, Activity.RESULT_OK, Intent().setData(Uri.fromFile(photo))
            )
        }
        val send = label(R.string.cd_send_photo)
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithContentDescription(send).fetchSemanticsNodes().isNotEmpty()
        }
        // Back: the composer now belongs to the public chat.
        compose.runOnIdle { channel = null }
        compose.onNodeWithContentDescription(send).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); sent.isNotEmpty() }

        assertEquals(listOf<Pair<String?, String?>>(null to "#synthetic"), sent)
    }

    @Test
    fun `only photos are offered where a video cannot be sent`() {
        compose.setContent { Sheet(channel = null, canSendVideo = false) }

        compose.onNodeWithText(label(R.string.media_tray_gallery)).assertExists()
        compose.onAllNodesWithText(label(R.string.media_type_video)).assertCountEquals(0)
        compose.onAllNodesWithText(label(R.string.media_tray_go_live)).assertCountEquals(0)
    }

    @Test
    fun `video is offered where it can be sent`() {
        compose.setContent { Sheet(channel = null) }

        compose.onNodeWithText(label(R.string.media_type_video)).assertExists()
    }
}
