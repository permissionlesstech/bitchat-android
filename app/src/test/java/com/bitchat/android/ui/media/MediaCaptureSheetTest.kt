package com.bitchat.android.ui.media

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.lifecycle.ProcessCameraProvider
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import com.bitchat.android.R
import com.bitchat.android.features.video.LiveVideoCapture
import com.bitchat.android.features.video.LiveVideoCaptureStats
import com.bitchat.android.features.video.LiveVideoQuality
import com.bitchat.android.features.video.LiveVideoTarget
import com.bitchat.android.ui.ComposerAttachment
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeCameraProviderCompanion::class])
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
    private fun WithLabels(owner: TestLifecycleOwner? = null, content: @Composable () -> Unit) {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        val resources = object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = label(id)
        }
        val body: @Composable () -> Unit = {
            CompositionLocalProvider(LocalResources provides resources, LocalActivityResultRegistryOwner provides pickers, content = content)
        }
        if (owner != null) CompositionLocalProvider(LocalLifecycleOwner provides owner, content = body) else body()
    }

    @Composable
    private fun Sheet(
        channel: String?,
        canSendVideo: Boolean = true,
        canSendFiles: Boolean = true,
        canGoLive: Boolean = false,
        owner: TestLifecycleOwner? = null,
        onAttach: (String?, String?, ComposerAttachment) -> Unit = { _, _, _ -> },
        onStreamEnded: (String?, String?, String) -> Unit = { _, _, _ -> },
        onClose: () -> Unit = {},
        captureFactory: (File, LiveVideoTarget?, LiveVideoQuality, Boolean) -> LiveVideoCapture =
            { dir, target, quality, audio -> LiveVideoCapture(dir, target, quality, audio) }
    ) {
        WithLabels(owner) {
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
                onAttach = onAttach,
                onStreamEnded = onStreamEnded,
                onPickFromGallery = { galleryOpenedWithVideos += it },
                onPickFile = { filesOpened++ },
                onClose = onClose,
                captureFactory = captureFactory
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

    private fun mockCapture(
        elapsedMs: Long = 1_500L,
        onStats: () -> Unit = {},
        onStart: ((() -> Boolean) -> File?)? = null,
        onStop: ((Boolean) -> File?)? = null
    ): LiveVideoCapture = mock<LiveVideoCapture>().also { cap ->
        val stats = mock<LiveVideoCaptureStats>()
        whenever(cap.stats()).thenAnswer { onStats(); stats }
        whenever(cap.elapsedMs()).thenReturn(elapsedMs)
        whenever(cap.start(any())).thenAnswer { onStart?.invoke(it.getArgument(0)) }
        whenever(cap.stop(any())).thenAnswer { onStop?.invoke(it.getArgument(0)) }
    }

    private fun awaitMain(condition: () -> Boolean) = compose.waitUntil(3_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun awaitIdlePhase() = awaitMain {
        compose.onAllNodesWithText(label(R.string.video_finishing)).fetchSemanticsNodes().isEmpty()
    }

    private fun tapShutter() {
        compose.onNodeWithContentDescription(label(R.string.cd_shutter)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun prepareCapture(): TestLifecycleOwner {
        ShadowToast.reset()
        shadowOf(RuntimeEnvironment.getApplication())
            .grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        return TestLifecycleOwner(Lifecycle.State.RESUMED)
    }

    private fun TestLifecycleOwner.emit(vararg events: Lifecycle.Event) =
        compose.runOnIdle { events.forEach(::handleLifecycleEvent) }

    @Test
    fun `stopping the app while recording a clip cancels it and allows a fresh recording`() {
        val owner = prepareCapture()
        val running = listOf(AtomicBoolean(false), AtomicBoolean(false))
        val stopped = listOf(CountDownLatch(1), CountDownLatch(1))
        val created = mutableListOf<LiveVideoCapture>()
        val attached = mutableListOf<ComposerAttachment>()
        compose.setContent {
            Sheet(channel = null, owner = owner, onAttach = { _, _, a -> attached += a }) { _, _, _, _ ->
                val i = created.size
                mockCapture(
                    onStats = { running[i].set(true) },
                    onStart = { File("clip.mp4") },
                    onStop = {
                        stopped[i].countDown()
                        null
                    }
                ).also { created += it }
            }
        }
        openCamera()
        tap(R.string.video_mode_clip)
        tapShutter()
        awaitMain { running[0].get() }
        owner.emit(Lifecycle.Event.ON_STOP)
        assertTrue("Active clip must stop on ON_STOP", stopped[0].await(3, TimeUnit.SECONDS))
        awaitIdlePhase()
        verify(created[0], times(1)).stop(true)
        assertTrue(attached.isEmpty())
        assertEquals(0, ShadowToast.shownToastCount())
        owner.emit(Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME)
        tapShutter()
        assertEquals(2, created.size)
        awaitMain { running[1].get() }
        owner.emit(Lifecycle.Event.ON_STOP)
        assertTrue(stopped[1].await(3, TimeUnit.SECONDS))
    }

    @Test
    fun `stopping the app during a live broadcast ends it and closes without animating`() {
        val owner = prepareCapture()
        val running = AtomicBoolean(false)
        val stopped = CountDownLatch(1)
        val streamed = mutableListOf<String>()
        var closes = 0
        val file = File("live.mp4")
        lateinit var capture: LiveVideoCapture
        try {
            compose.setContent {
                Sheet(
                    channel = null,
                    canGoLive = true,
                    owner = owner,
                    onStreamEnded = { _, _, path -> streamed += path },
                    onClose = { closes++ }
                ) { _, _, _, _ ->
                    mockCapture(
                        elapsedMs = 2_000L,
                        onStats = { running.set(true) },
                        onStart = { file },
                        onStop = { canceled ->
                            if (!canceled) stopped.countDown()
                            if (canceled) null else file
                        }
                    ).also { capture = it }
                }
            }
            tap(R.string.media_tray_go_live)
            tapShutter()
            awaitMain { running.get() }
            compose.mainClock.autoAdvance = false
            owner.emit(Lifecycle.Event.ON_STOP)
            assertTrue("Active live stream must stop on ON_STOP", stopped.await(3, TimeUnit.SECONDS))
            awaitMain { closes == 1 }
            verify(capture, times(1)).stop(false)
            assertEquals(listOf(file.absolutePath), streamed)
            assertEquals(0, ShadowToast.shownToastCount())
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun `stopping the app during a live broadcast closes even when saving the file fails`() {
        val owner = prepareCapture()
        val running = AtomicBoolean(false)
        val stopped = CountDownLatch(1)
        val streamed = mutableListOf<String>()
        var closes = 0
        lateinit var capture: LiveVideoCapture
        try {
            compose.setContent {
                Sheet(
                    channel = null,
                    canGoLive = true,
                    owner = owner,
                    onStreamEnded = { _, _, path -> streamed += path },
                    onClose = { closes++ }
                ) { _, _, _, _ ->
                    mockCapture(
                        elapsedMs = 2_000L,
                        onStats = { running.set(true) },
                        onStart = { File("live_no_file.mp4") },
                        onStop = { canceled ->
                            if (!canceled) stopped.countDown()
                            null
                        }
                    ).also { capture = it }
                }
            }
            tap(R.string.media_tray_go_live)
            tapShutter()
            awaitMain { running.get() }
            compose.mainClock.autoAdvance = false
            owner.emit(Lifecycle.Event.ON_STOP)
            assertTrue("Active live stream must stop on ON_STOP", stopped.await(3, TimeUnit.SECONDS))
            awaitMain { closes == 1 }
            verify(capture, times(1)).stop(false)
            assertTrue(streamed.isEmpty())
            assertEquals(0, ShadowToast.shownToastCount())
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun `stopping the app while capture is starting cancels it without lockout or toast`() {
        val owner = prepareCapture()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopped = listOf(CountDownLatch(1), CountDownLatch(1))
        val secondRunning = AtomicBoolean(false)
        val isCanceledRef = AtomicReference<(() -> Boolean)?>(null)
        val created = mutableListOf<LiveVideoCapture>()
        try {
            compose.setContent {
                Sheet(channel = null, owner = owner) { _, _, _, _ ->
                    val i = created.size
                    mockCapture(
                        elapsedMs = 0L,
                        onStats = { if (i == 1) secondRunning.set(true) },
                        onStart = { isCanceled ->
                            if (i == 0) {
                                isCanceledRef.set(isCanceled)
                                entered.countDown()
                                release.await(5, TimeUnit.SECONDS)
                            }
                            File("start.mp4")
                        },
                        onStop = { canceled ->
                            if (canceled) stopped[i].countDown()
                            null
                        }
                    ).also { created += it }
                }
            }
            openCamera()
            tap(R.string.video_mode_clip)
            tapShutter()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFalse(isCanceledRef.get()!!.invoke())
            owner.emit(Lifecycle.Event.ON_STOP)
            assertTrue(isCanceledRef.get()!!.invoke())
            owner.emit(Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME)
            tapShutter() // Blocked while startup teardown is still in flight.
            assertEquals(1, created.size)
            release.countDown()
            assertTrue("Starting capture must stop with canceled=true", stopped[0].await(3, TimeUnit.SECONDS))
            awaitIdlePhase()
            verify(created[0], times(1)).stop(true)
            assertEquals(0, ShadowToast.shownToastCount())
            tapShutter()
            assertEquals(2, created.size)
            awaitMain { secondRunning.get() }
            owner.emit(Lifecycle.Event.ON_STOP)
            assertTrue(stopped[1].await(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `disposing while capture is starting cancels the started capture without leaking`() {
        prepareCapture()
        var shown by mutableStateOf(true)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        lateinit var capture: LiveVideoCapture
        try {
            compose.setContent {
                if (shown) {
                    Sheet(channel = null) { _, _, _, _ ->
                        mockCapture(
                            onStart = {
                                entered.countDown()
                                release.await(5, TimeUnit.SECONDS)
                                File("dispose.mp4")
                            },
                            onStop = { canceled ->
                                if (canceled) stopped.countDown()
                                null
                            }
                        ).also { capture = it }
                    }
                }
            }
            openCamera()
            tap(R.string.video_mode_clip)
            tapShutter()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            compose.runOnIdle { shown = false }
            compose.waitForIdle()
            release.countDown()
            assertTrue("Disposed starting capture must stop with canceled=true", stopped.await(3, TimeUnit.SECONDS))
            verify(capture, times(1)).stop(true)
            verify(capture, never()).stop(false)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `starting a capture that is already canceled returns null without creating a file`() {
        val dir = Files.createTempDirectory("live_video_cancel_").toFile()
        try {
            val capture = LiveVideoCapture(dir, target = null, LiveVideoQuality.CLIP, audioEnabled = true)
            assertNull(capture.start(isCanceled = { true }))
            assertFalse(capture.isRunning)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}

@Implements(ProcessCameraProvider.Companion::class)
class FakeCameraProviderCompanion {
    @Implementation
    fun getInstance(context: Context): ListenableFuture<ProcessCameraProvider> = mock<ProcessCameraProvider>().let { p ->
        object : ListenableFuture<ProcessCameraProvider> {
            override fun addListener(r: Runnable, e: Executor) = e.execute(r)
            override fun cancel(mayInterruptIfRunning: Boolean) = false
            override fun isCancelled() = false
            override fun isDone() = true
            override fun get() = p
            override fun get(t: Long, u: TimeUnit) = p
        }
    }
}
