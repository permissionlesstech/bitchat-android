package com.bitchat.android.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import com.bitchat.android.ui.media.AttachmentPicker
import com.bitchat.android.ui.media.PreparedAttachment
import com.bitchat.android.ui.media.rememberAttachmentPicker
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** A photo belongs to the conversation it was picked in, not to the one shown when it is ready. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AttachmentPickerTest {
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

    private var channel by mutableStateOf<String?>("#synthetic")
    private val sent = mutableListOf<Triple<String?, String?, ComposerAttachment>>()
    private val problems = mutableListOf<ComposerProblem>()
    private lateinit var picker: AttachmentPicker

    private fun setContent(prepared: () -> PreparedAttachment) {
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers) {
                picker = rememberAttachmentPicker(
                    peerID = null,
                    channel = channel,
                    preparePhoto = { _, _ -> prepared() },
                    onProblem = { problems += it },
                    onReady = { peerID, toChannel, attachment -> sent += Triple(peerID, toChannel, attachment) }
                )
            }
        }
    }

    private fun choosePhoto() {
        compose.runOnIdle { picker.pickPhoto() }
        compose.waitForIdle()
        val request = launchedRequest
        assertNotNull(request)
        compose.runOnIdle {
            pickers.activityResultRegistry.dispatchResult(
                request!!, Activity.RESULT_OK, Intent().setData(Uri.parse("content://synthetic/1"))
            )
        }
    }

    private fun waitUntil(condition: () -> Boolean) = compose.waitUntil(5_000) {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        condition()
    }

    @Test
    fun `leaving the channel while a photo is prepared does not make it public`() {
        val prepared = CountDownLatch(1)
        setContent { prepared.await(); PreparedAttachment("photo.jpg") }

        choosePhoto()
        compose.runOnIdle { assertTrue(picker.isPreparing) }
        // Back: the composer now belongs to the public chat.
        compose.runOnIdle { channel = null }
        compose.waitForIdle()
        prepared.countDown()
        waitUntil { sent.isNotEmpty() }

        assertEquals(
            listOf(Triple(null, "#synthetic", ComposerAttachment("photo.jpg", AttachmentKind.Photo))),
            sent
        )
        assertFalse(picker.isPreparing)
    }

    @Test
    fun `a photo that cannot be read is reported instead of dropped`() {
        setContent { PreparedAttachment(problem = ComposerProblem.PhotoUnreadable) }

        choosePhoto()
        waitUntil { problems.isNotEmpty() }

        assertEquals(listOf(ComposerProblem.PhotoUnreadable), problems)
        assertTrue(sent.isEmpty())
    }

    private fun answerCameraRequest(granted: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        val result = if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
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
                        intArrayOf(result)
                    )
            )
        }
        compose.waitForIdle()
    }

    @Test
    fun `allowing the camera for the first time goes on to the camera`() {
        setContent { PreparedAttachment("photo.jpg") }
        compose.runOnIdle { picker.takePhoto() }
        assertNotNull(launchedRequest)

        answerCameraRequest(granted = true)

        // There is no file provider in unit tests, so the attempt itself is what shows.
        assertEquals(listOf(ComposerProblem.CameraUnavailable), problems)
    }

    @Test
    fun `the final no to the camera says that settings are needed`() {
        val packages = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        packages.setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, true)
        setContent { PreparedAttachment("photo.jpg") }
        compose.runOnIdle { picker.takePhoto() }
        packages.setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, false)

        answerCameraRequest(granted = false)

        assertEquals(listOf(ComposerProblem.CameraBlocked), problems)
    }
}
