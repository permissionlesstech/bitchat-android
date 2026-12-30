package com.bitchat.android.ui

import com.bitchat.android.ui.verification.ScannerView
import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ScannerCameraRobolectricTest {
    private val compose = createComposeRule()

    /** The code reader comes with Google Play services, which are not here. */
    private val barcodeScanning: MockedStatic<BarcodeScanning> = mockStatic(BarcodeScanning::class.java)

    private val codeReader = mock<BarcodeScanner>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
                barcodeScanning.`when`<BarcodeScanner> {
                    BarcodeScanning.getClient(any<BarcodeScannerOptions>())
                }.thenReturn(codeReader)
            }

            override fun after() = barcodeScanning.close()
        })
        .around(compose)

    private val camera = mock<ProcessCameraProvider>()
    private val getting = CompletableDeferred<ProcessCameraProvider>()
    private var isShown by mutableStateOf(true)
    private var isUnavailable = false

    private fun openScanner() {
        compose.setContent {
            if (isShown) {
                ScannerView(
                    onScan = {},
                    onUnavailable = { isUnavailable = true },
                    awaitCameraProvider = { getting.await() }
                )
            }
        }
        compose.waitForIdle()
    }

    private fun leaveScanner() {
        isShown = false
        compose.waitForIdle()
    }

    @Test
    fun `a camera that is ready only after the scanner was left stays off`() {
        openScanner()
        leaveScanner()

        getting.complete(camera)
        compose.waitForIdle()

        verify(camera, never()).bindToLifecycle(any(), any(), any(), any())
        assertFalse(isUnavailable)
    }

    @Test
    fun `leaving the scanner turns its camera off`() {
        openScanner()
        getting.complete(camera)
        compose.waitForIdle()
        val used = argumentCaptor<UseCase>()
        verify(camera).bindToLifecycle(any(), any(), used.capture(), used.capture())
        verify(camera, never()).unbind(any(), any())

        leaveScanner()

        verify(camera).unbind(used.firstValue, used.secondValue)
        verify(codeReader).close()
        assertFalse(isUnavailable)
    }

    @Test
    fun `a camera that cannot be had is reported`() {
        openScanner()
        getting.completeExceptionally(IllegalStateException("synthetic failure"))
        compose.waitForIdle()

        assertTrue(isUnavailable)
    }
}
