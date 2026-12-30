package com.bitchat.android.ui.media

import com.bitchat.android.ui.media.capture.CameraMode
import com.bitchat.android.ui.media.capture.CapturePhase
import com.bitchat.android.ui.media.capture.HoldState
import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import com.bitchat.android.R
import com.bitchat.android.features.video.LiveVideoTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    private val galleryOpenedWithVideos = mutableListOf<Boolean>()
    private var filesOpened = 0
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
    private fun WithLabels(content: @Composable () -> Unit) {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        val resources = object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = label(id)
        }
        CompositionLocalProvider(
            LocalResources provides resources,
            LocalActivityResultRegistryOwner provides pickers,
            content = content
        )
    }

    @Composable
    private fun Sheet(
        channel: String?,
        canSendVideo: Boolean = true,
        canSendFiles: Boolean = true,
        canGoLive: Boolean = false
    ) {
        WithLabels {
            MediaCaptureSheet(
                openedForPeer = null,
                openedForChannel = channel,
                recipient = "everyone",
                videoActions = VideoComposerActions(
                    canSendVideo = { _, _ -> canSendVideo },
                    createLiveTarget = { _, _ -> if (canGoLive) LiveVideoTarget { } else null }
                ),
                canSendFiles = canSendFiles,
                startInCamera = false,
                onAttach = { _, _, _ -> },
                onStreamEnded = { _, _, _ -> },
                onPickFromGallery = { galleryOpenedWithVideos += it },
                onPickFile = { filesOpened++ },
                onClose = {}
            )
        }
    }

    private fun tap(id: Int) {
        compose.onNodeWithText(label(id)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun answerCameraRequest(granted: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        if (granted) shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        val request = launchedRequest!!
        launchedRequest = null
        compose.runOnIdle {
            pickers.activityResultRegistry.dispatchResult(
                request, Activity.RESULT_OK,
                Intent()
                    .putExtra(
                        ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSIONS,
                        arrayOf(Manifest.permission.CAMERA)
                    )
                    .putExtra(
                        ActivityResultContracts.RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS,
                        intArrayOf(if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED)
                    )
            )
        }
        compose.waitForIdle()
    }

    private fun openCamera() {
        compose.onNodeWithContentDescription(label(R.string.attach_camera))
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    @Test
    fun `the gallery offers videos only where one can be sent`() {
        var canSendVideo by mutableStateOf(true)
        compose.setContent { key(canSendVideo) { Sheet(channel = null, canSendVideo = canSendVideo) } }
        tap(R.string.media_tray_gallery)
        compose.runOnIdle { canSendVideo = false }
        tap(R.string.media_tray_gallery)

        assertEquals(listOf(true, false), galleryOpenedWithVideos)
    }

    @Test
    fun `files are offered where they can be sent`() {
        compose.setContent { Sheet(channel = null) }

        tap(R.string.remote_media_file)

        assertEquals(1, filesOpened)
    }

    @Test
    fun `files are not offered where they cannot be sent`() {
        compose.setContent { Sheet(channel = null, canSendFiles = false) }

        compose.onAllNodesWithText(label(R.string.remote_media_file)).assertCountEquals(0)
    }

    @Test
    fun `opening the camera asks for it and says who gets the picture`() {
        compose.setContent { Sheet(channel = null) }
        openCamera()

        assertNotNull(launchedRequest)
        compose.onNodeWithText("everyone").assertExists()
        compose.onNodeWithText(label(R.string.video_grant_camera)).assertExists()
        // There is nothing to take a picture with yet.
        compose.onNodeWithContentDescription(label(R.string.cd_shutter)).assertIsNotEnabled()
    }

    @Test
    fun `the final no to the camera says that settings are needed`() {
        val packages = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        packages.setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, true)
        compose.setContent { Sheet(channel = null) }
        openCamera()
        packages.setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, false)

        answerCameraRequest(granted = false)

        compose.onNodeWithText(label(R.string.composer_camera_blocked)).assertExists()
        compose.onNodeWithText(label(R.string.crew_open_settings)).assertExists()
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

    @Test
    fun `switching between photo and video is felt`() {
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            Sheet(channel = null)
        }
        openCamera()

        tap(R.string.video_mode_clip)

        compose.onNodeWithText(label(R.string.video_mode_clip)).assertIsSelected()
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, shadowOf(view).lastHapticFeedbackPerformed())
        tap(R.string.camera_mode_photo)
        compose.onNodeWithText(label(R.string.camera_mode_photo)).assertIsSelected()
    }

    @Test
    fun `the check after a photo is where the shutter was`() {
        var phase by mutableStateOf(CapturePhase.IDLE)
        compose.setContent {
            WithLabels {
                StageChrome(
                    geometry = CaptureLayout.compute(320f, 640f, 0f, 0f, LocalDensity.current, withFileRow = false),
                    heightPx = 640f,
                    recipient = "everyone",
                    topInset = 0f,
                    bottomInset = 0f,
                    mode = CameraMode.PHOTO,
                    phase = phase,
                    hold = HoldState.NONE,
                    holdProgress = 0f,
                    videoEnabled = true,
                    goesLive = false,
                    micOn = false,
                    captureHasAudio = false,
                    clipProgress = 0f,
                    flipTurns = 0f,
                    keepingDraft = false,
                    hasCamera = true,
                    onBack = {},
                    onMic = {},
                    onFlip = {},
                    onGallery = {},
                    onMode = {},
                    onShutter = {},
                    onHoldDrag = {},
                    onRetake = {},
                    onKeep = {}
                )
            }
        }
        fun center(id: Int) =
            compose.onNodeWithContentDescription(label(id)).fetchSemanticsNode().boundsInRoot.center
        val shutter = center(R.string.cd_shutter)

        compose.runOnIdle { phase = CapturePhase.REVIEW }
        compose.waitForIdle()

        val check = center(R.string.cd_attach)
        assertEquals(shutter.x, check.x, 1f)
        assertEquals(shutter.y, check.y, 1f)
    }

    private fun liveShutters() = compose.onAllNodesWithText(label(R.string.video_live_badge))

    @Test
    fun `a video goes out live only once that is switched on`() {
        compose.setContent { Sheet(channel = null, canGoLive = true) }
        openCamera()
        tap(R.string.video_mode_clip)

        compose.onNodeWithText(label(R.string.video_live_broadcast)).assertIsOff()
        liveShutters().assertCountEquals(0)

        tap(R.string.video_live_broadcast)

        compose.onNodeWithText(label(R.string.video_live_broadcast)).assertIsOn()
        compose.onNodeWithText(label(R.string.video_quality_low)).assertExists()
        liveShutters().assertCountEquals(1)
    }

    @Test
    fun `go live opens the camera with the broadcast switched on`() {
        compose.setContent { Sheet(channel = null, canGoLive = true) }

        tap(R.string.media_tray_go_live)

        compose.onNodeWithText(label(R.string.video_live_broadcast)).assertIsOn()
        liveShutters().assertCountEquals(1)
    }

    @Test
    fun `a broadcast nobody can watch says that it becomes a clip`() {
        compose.setContent { Sheet(channel = null, canGoLive = false) }
        openCamera()
        tap(R.string.video_mode_clip)
        compose.onAllNodesWithText(label(R.string.video_live_nobody_nearby)).assertCountEquals(0)

        tap(R.string.video_live_broadcast)

        compose.onNodeWithText(label(R.string.video_live_nobody_nearby)).assertExists()
        liveShutters().assertCountEquals(0)
    }

    @Test
    fun `the timeline of a clip fits between it and the check on every screen`() {
        for ((width, height) in listOf(320f to 568f, 360f to 640f, 393f to 852f, 448f to 997f, 800f to 1280f)) {
            val layout = CaptureLayout.compute(width, height, 24f, 24f, Density(1f), withFileRow = false)
            val shutterTop = layout.frame.bottom + (height - 24f - layout.frame.bottom - 148f) / 2f

            assertTrue(layout.timeline.top >= layout.clipFrame.bottom + 8f)
            assertTrue(layout.timeline.bottom <= shutterTop - 6f)
            assertEquals(layout.frame.top, layout.clipFrame.top, 0.1f)
            assertTrue(layout.clipFrame.height <= layout.frame.height + 0.1f)
            assertTrue(layout.clipFrame.height > layout.frame.height * 0.8f)
        }
    }
}
