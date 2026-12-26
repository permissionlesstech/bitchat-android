package com.bitchat.android.ui.media.capture

import android.graphics.Bitmap
import android.media.Image
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * One CameraX binding shared by the tray's camera tile and the full camera view, so expanding the
 * tile into the camera never rebinds or flashes black. It carries a preview, a YUV analysis stream
 * (fed to the live encoder while recording) and a still-capture use case for photos.
 */
@Stable
internal class CameraSession {
    val surfaceRequest = MutableStateFlow<SurfaceRequest?>(null)

    /** A tiny upright snapshot of the scene, blurred on screen into the ambient fill around the frame. */
    val ambient = MutableStateFlow<ImageBitmap?>(null)

    /** The camera could not be opened: there is none, or another app holds it. */
    var isUnavailable by mutableStateOf(false)
        internal set

    @Volatile var imageCapture: ImageCapture? = null

    /** Receives every analysis picture and its rotation; set while a recording may need frames. */
    @Volatile var frameSink: ((Image, Int) -> Unit)? = null

    @Volatile var ambientEnabled: Boolean = false

    @Volatile var mirrored: Boolean = false

    @Volatile private var lastAmbientNs = 0L

    internal fun sampleAmbient(image: Image, rotationDegrees: Int) {
        if (!ambientEnabled) return
        val now = System.nanoTime()
        if (now - lastAmbientNs < AMBIENT_INTERVAL_NS) return
        lastAmbientNs = now
        val planes = image.planes
        if (planes.size < 3) return
        val sample = runCatching {
            CameraAmbient.sample(
                width = image.width,
                height = image.height,
                y = planes[0].buffer,
                yRowStride = planes[0].rowStride,
                yPixelStride = planes[0].pixelStride,
                u = planes[1].buffer,
                v = planes[2].buffer,
                uvRowStride = planes[1].rowStride,
                uvPixelStride = planes[1].pixelStride,
                rotationDegrees = rotationDegrees,
                mirrored = mirrored
            )
        }.getOrNull() ?: return
        ambient.value = Bitmap.createBitmap(sample.pixels, sample.width, sample.height, Bitmap.Config.ARGB_8888)
            .asImageBitmap()
    }

    private companion object {
        const val AMBIENT_INTERVAL_NS = 300_000_000L
    }
}

/**
 * Binds the camera while [enabled]. Flipping [useFrontCamera] rebinds in place; a running
 * recording keeps receiving frames through [CameraSession.frameSink] from the new lens.
 */
@androidx.annotation.OptIn(ExperimentalGetImage::class)
@Composable
internal fun rememberCameraSession(enabled: Boolean, useFrontCamera: Boolean): CameraSession {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val session = remember { CameraSession() }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    session.mirrored = useFrontCamera

    DisposableEffect(enabled, useFrontCamera, lifecycleOwner) {
        if (!enabled) return@DisposableEffect onDispose { }
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var effectDisposed = false
        val bound = mutableListOf<UseCase>()
        providerFuture.addListener({
            if (effectDisposed) return@addListener
            val cameraProvider = runCatching { providerFuture.get() }.getOrNull()
            if (cameraProvider == null) {
                session.isUnavailable = true
                return@addListener
            }
            if (effectDisposed) return@addListener
            provider = cameraProvider
            // Preview, analysis and stills all share the sensor's 4:3 field of view, so the
            // on-screen frame, the live stream and the photo show exactly the same picture.
            val aspect = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            val preview = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
                .build()
                .also { it.setSurfaceProvider { request -> session.surfaceRequest.value = request } }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(aspect)
                        .setResolutionStrategy(
                            ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        )
                        .build()
                )
                .build()
                .also { useCase ->
                    useCase.setAnalyzer(analysisExecutor) { proxy ->
                        try {
                            val image = proxy.image
                            if (image != null) {
                                val rotation = proxy.imageInfo.rotationDegrees
                                session.frameSink?.invoke(image, rotation)
                                session.sampleAmbient(image, rotation)
                            }
                        } finally {
                            proxy.close()
                        }
                    }
                }
            val stills = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(aspect)
                        .setResolutionStrategy(
                            ResolutionStrategy(Size(2048, 1536), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                        )
                        .build()
                )
                .build()
            val selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            runCatching {
                cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, analysis, stills)
                bound += listOf(preview, analysis, stills)
                session.imageCapture = stills
            }.recoverCatching {
                // A few LEGACY cameras cannot stream three use cases at once; keep video working.
                Log.w(TAG, "Three-use-case bind failed, retrying without stills: ${it.message}")
                cameraProvider.unbind(preview, analysis, stills)
                cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                bound += listOf(preview, analysis)
            }.onFailure { Log.w(TAG, "Camera bind failed: ${it.message}") }
            session.isUnavailable = bound.isEmpty()
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            effectDisposed = true
            session.imageCapture = null
            session.surfaceRequest.value = null
            if (bound.isNotEmpty()) {
                runCatching { provider?.unbind(*bound.toTypedArray()) }
                bound.clear()
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { analysisExecutor.shutdown() }
    }
    return session
}

private const val TAG = "CameraSession"

/**
 * Turns a YUV_420_888 picture into a handful of upright RGB samples for the ambient backdrop. Each is
 * the average of its patch of the picture: single points of a patterned scene would jump between
 * light and dark with the slightest movement of the hand.
 */
internal object CameraAmbient {
    const val COLUMNS = 12

    /** Points read along each side of a patch. */
    private const val POINTS = 24

    class Sample(val width: Int, val height: Int, val pixels: IntArray)

    fun sample(
        width: Int,
        height: Int,
        y: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        u: ByteBuffer,
        v: ByteBuffer,
        uvRowStride: Int,
        uvPixelStride: Int,
        rotationDegrees: Int,
        mirrored: Boolean,
        columns: Int = COLUMNS
    ): Sample {
        require(width > 0 && height > 0 && columns > 0)
        val rotation = ((rotationDegrees % 360) + 360) % 360
        val uprightWidth = if (rotation % 180 == 0) width else height
        val uprightHeight = if (rotation % 180 == 0) height else width
        val outWidth = columns
        val outHeight = ((columns.toLong() * uprightHeight + uprightWidth / 2) / uprightWidth).toInt().coerceAtLeast(1)
        val pixels = IntArray(outWidth * outHeight)
        for (row in 0 until outHeight) {
            for (column in 0 until outWidth) {
                var lumaSum = 0
                var cbSum = 0
                var crSum = 0
                for (point in 0 until POINTS * POINTS) {
                    val fy = (row + (point / POINTS + 0.5f) / POINTS) / outHeight
                    var fx = (column + (point % POINTS + 0.5f) / POINTS) / outWidth
                    // The front preview is mirrored; mirror the backdrop with it.
                    if (mirrored) fx = 1f - fx
                    val sx: Float
                    val sy: Float
                    when (rotation) {
                        90 -> { sx = fy; sy = 1f - fx }
                        180 -> { sx = 1f - fx; sy = 1f - fy }
                        270 -> { sx = 1f - fy; sy = fx }
                        else -> { sx = fx; sy = fy }
                    }
                    val x = (sx * width).toInt().coerceIn(0, width - 1)
                    val yy = (sy * height).toInt().coerceIn(0, height - 1)
                    val uvIndex = (yy / 2) * uvRowStride + (x / 2) * uvPixelStride
                    lumaSum += y.byteAt(yy * yRowStride + x * yPixelStride, 0)
                    cbSum += u.byteAt(uvIndex, 128) - 128
                    crSum += v.byteAt(uvIndex, 128) - 128
                }
                val luma = lumaSum / (POINTS * POINTS).toFloat()
                val cb = cbSum / (POINTS * POINTS).toFloat()
                val cr = crSum / (POINTS * POINTS).toFloat()
                val r = (luma + 1.402f * cr).toInt().coerceIn(0, 255)
                val g = (luma - 0.344f * cb - 0.714f * cr).toInt().coerceIn(0, 255)
                val b = (luma + 1.772f * cb).toInt().coerceIn(0, 255)
                pixels[row * outWidth + column] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Sample(outWidth, outHeight, pixels)
    }

    private fun ByteBuffer.byteAt(index: Int, fallback: Int): Int =
        if (index in 0 until limit()) get(index).toInt() and 0xFF else fallback
}
