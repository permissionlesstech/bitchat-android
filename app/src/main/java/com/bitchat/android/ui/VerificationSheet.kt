package com.bitchat.android.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.Row
import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.os.SystemClock
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.compose.runtime.LaunchedEffect
import android.util.Log
import android.util.Size
import androidx.annotation.StringRes
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.invite.InviteLink
import com.bitchat.android.onboarding.CameraPermission
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.Buffer
import java.util.concurrent.Executors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerificationSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier,
    targetPeerID: String? = null,
    startsScanning: Boolean = false,
    onInviteScanned: (String) -> Unit = {}
) {
    if (!isPresented) return

    var selectedTab by rememberSaveable { mutableStateOf(if (startsScanning) 1 else 0) } // 0 = My Code, 1 = Scan
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val qrString = rememberMyQrString(viewModel, nickname)
    val scan by viewModel.qrScan.collectAsStateWithLifecycle()
    // Their code is read: now they need ours, and this page says how the check goes.
    val isCodeRead = scan is QrScan.Checking
    LaunchedEffect(isCodeRead) { if (isCodeRead) selectedTab = 0 }

    BitchatScreenContainer(
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.Top
        ) {
            BitchatSheetTopBar(
                onClose = onDismiss,
                title = { BitchatSheetTitle(text = stringResource(R.string.verify_title)) },
                modifier = Modifier.padding(bottom = 8.dp)
            )

            // Tabs: one sunken track, the selected side lifted as a card.
            PaperSegmented(
                options = listOf(0, 1),
                selected = selectedTab,
                onSelect = { selectedTab = it },
                label = { tab -> stringResource(if (tab == 0) R.string.verify_tab_my_qr else R.string.verify_tab_scan) },
                modifier = Modifier.padding(horizontal = PaperSpacing.Screen)
            )

            Spacer(modifier = Modifier.height(PaperSpacing.Group))

            // Content
            Crossfade(
                targetState = selectedTab,
                label = "VerificationTabCrossfade",
                modifier = Modifier.weight(1f)
            ) { tab ->
                when (tab) {
                    0 -> MyQrTabContent(
                        qrString = qrString,
                        nickname = nickname,
                        scan = scan
                    )
                    1 -> ScanTabContent(
                        scan = scan,
                        onScan = { code ->
                            if (InviteLink.parse(code) != null) {
                                onInviteScanned(code)
                            } else {
                                viewModel.scanQR(code)
                            }
                        }
                    )
                }
            }

            // Unverify Action
            val peerID = targetPeerID
            val fingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()

            if (peerID != null) {
                val fingerprint = viewModel.getMeshPeerFingerprint(peerID)
                val isVerified = fingerprint != null && fingerprints.contains(fingerprint)
                var asksToRemove by remember(isVerified) { mutableStateOf(false) }
                if (asksToRemove) {
                    RemoveVerificationDialog(
                        name = viewModel.resolvePeerDisplayNameForFingerprint(peerID),
                        onConfirm = { viewModel.unverifyFingerprint(peerID) },
                        onDismiss = { asksToRemove = false }
                    )
                }
                PaperReveal(isVerified) {
                    PaperButton(
                        text = stringResource(R.string.verify_remove),
                        onClick = { if (isVerified) asksToRemove = true },
                        style = PaperButtonStyle.Destructive,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PaperSpacing.Screen)
                            .padding(top = 16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MyQrTabContent(
    qrString: String,
    nickname: String,
    scan: QrScan?
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PaperSpacing.Screen),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        PaperReveal(scan) { shown ->
            QrScanCard(shown, Modifier.padding(bottom = PaperSpacing.Group - 8.dp))
        }
        Spacer(modifier = Modifier.height(8.dp))

        PaperSwap(qrString, alignment = Alignment.TopCenter, contentKey = { it.isNotBlank() }) { data ->
            if (data.isNotBlank()) {
                QrCard(data = data, nickname = nickname)
            } else {
                Column(
                    modifier = Modifier
                        .size(280.dp)
                        .background(palette.sunken, PaperShapes.Card),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    PaperHeroIcon(
                        icon = PaperIcons.QrCode,
                        tint = palette.inkFaint,
                        size = PaperEmptyIconSize
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.verify_qr_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // User Nickname
        Text(
            text = nickname,
            style = MaterialTheme.typography.headlineSmall,
            color = palette.ink,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        MonoLabel(text = stringResource(R.string.app_name))

        Spacer(modifier = Modifier.height(16.dp))
    }
}

/** Says how the last scan went, so that a camera pointed at a code is never met with silence. */
@Composable
internal fun QrScanCard(scan: QrScan, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    PaperSwap(
        state = scan,
        modifier = modifier
            .fillMaxWidth()
            .paperSurface(palette, PaperShapes.CardSmall, palette.card, PaperElevation.Floating)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
    ) { shown ->
        // Only the news is read out, not what it takes the place of.
        QrScanStatus(shown, if (shown == scan) Modifier else Modifier.clearAndSetSemantics { })
    }
}

@Composable
private fun QrScanStatus(scan: QrScan, modifier: Modifier) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (scan) {
            is QrScan.Checking -> CircularProgressIndicator(
                modifier = Modifier.size(20.dp).padding(1.dp),
                strokeWidth = 2.dp,
                color = palette.inkMuted,
                trackColor = Color.Transparent
            )
            is QrScan.Verified -> Icon(
                PaperIcons.CircleCheck, contentDescription = null, tint = palette.accentGreen, modifier = Modifier.size(20.dp)
            )
            else -> Icon(
                PaperIcons.CircleAlert, contentDescription = null, tint = palette.accentOrange, modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = when (scan) {
                QrScan.NotACode -> stringResource(R.string.verify_scan_not_a_code)
                QrScan.Expired -> stringResource(R.string.verify_scan_expired)
                QrScan.OwnCode -> stringResource(R.string.verify_scan_own_code)
                is QrScan.NotConnected -> stringResource(R.string.verify_scan_not_connected, scan.name)
                is QrScan.Checking -> stringResource(R.string.verify_scan_checking, scan.name)
                is QrScan.NoAnswer -> stringResource(R.string.verify_scan_no_answer, scan.name)
                is QrScan.Verified -> stringResource(R.string.verify_success_body, scan.name)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = palette.ink,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ScanTabContent(
    scan: QrScan?,
    onScan: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    var isCameraBroken by remember { mutableStateOf(false) }
    // Each try gets a scanner of its own, also while the last one is still fading out.
    var attempt by remember { mutableIntStateOf(0) }
    val permissionState = rememberPermissionRequester(CameraPermission)
    val obstacle = when {
        isCameraBroken -> CameraObstacle.BROKEN
        permissionState.isGranted -> null
        permissionState.isBlocked -> CameraObstacle.BLOCKED
        else -> CameraObstacle.NOT_ASKED
    }

    PaperSwap(
        state = obstacle to attempt,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = PaperSpacing.Screen),
        contentKey = { (obstacle, attempt) -> attempt.takeIf { obstacle == null } }
    ) { (shownObstacle, _) ->
        if (shownObstacle == null) {
            // Camera feed: a dark window cut into the paper.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(PaperShapes.Card)
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                ScannerView(onScan = onScan, onUnavailable = { isCameraBroken = true })

                // Viewfinder frame, drawn over the camera image.
                Box(
                    modifier = Modifier
                        .size(260.dp)
                        .border(2.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(22.dp))
                )

                // What went wrong takes the place of the prompt.
                PaperSwap(
                    state = scan,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    alignment = Alignment.BottomCenter,
                    contentKey = { it != null }
                ) { shown ->
                    if (shown != null) {
                        QrScanCard(scan = shown, modifier = Modifier.padding(16.dp))
                    } else {
                        Text(
                            text = stringResource(R.string.verify_scan_prompt_friend),
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink,
                            modifier = Modifier
                                .padding(bottom = 24.dp)
                                .paperSurface(palette, PaperShapes.Pill, palette.card, PaperElevation.Floating)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        } else {
            PaperCard(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PaperHeroIcon(icon = PaperIcons.ScanQrCode)
                        Spacer(modifier = Modifier.height(8.dp))
                        PaperSwap(shownObstacle.text, alignment = Alignment.TopCenter) { text ->
                            Text(
                                text = stringResource(text),
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.inkMuted,
                                textAlign = TextAlign.Center
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        PaperButton(
                            text = stringResource(shownObstacle.action),
                            onClick = {
                                when (obstacle) {
                                    // Out of the way, and this card on its way out.
                                    null -> Unit
                                    CameraObstacle.BROKEN -> {
                                        attempt++
                                        isCameraBroken = false
                                    }
                                    else -> permissionState.request()
                                }
                            },
                            style = PaperButtonStyle.Primary
                        )
                    }
                }
            }
        }
    }
}

/** Why there is no camera picture, and what to do about it. */
private enum class CameraObstacle(@StringRes val text: Int, @StringRes val action: Int) {
    NOT_ASKED(R.string.verify_camera_permission, R.string.verify_request_camera),
    BLOCKED(R.string.composer_camera_blocked, R.string.open_settings),
    BROKEN(R.string.composer_camera_unavailable, R.string.try_again)
}

/**
 * The camera belongs to this view: one coroutine gets it, reads from it and lets go of it. Leaving
 * the view ends that at any point, also while the camera is still being got ready.
 */
@Composable
internal fun ScannerView(
    onScan: (String) -> Unit,
    onUnavailable: () -> Unit,
    awaitCameraProvider: suspend (Context) -> ProcessCameraProvider = {
        ProcessCameraProvider.awaitInstance(it)
    }
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var surfaceRequest by remember { mutableStateOf<SurfaceRequest?>(null) }
    var hasPicture by remember { mutableStateOf(false) }
    val pictureAlpha by animateFloatAsState(
        if (hasPicture) 1f else 0f, tween(BitchatMotion.STANDARD_MS), label = "cameraPicture"
    )
    val onCodeState = rememberUpdatedState(onScan)
    val onUnavailableState = rememberUpdatedState(onUnavailable)

    LaunchedEffect(lifecycleOwner) {
        try {
            readCodes(
                provider = awaitCameraProvider(context),
                lifecycleOwner = lifecycleOwner,
                onSurfaceRequest = { surfaceRequest = it },
                onPicture = { hasPicture = true },
                onCode = { onCodeState.value(it) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("VerificationSheet", "Failed to bind camera: ${e.message}")
            onUnavailableState.value()
        }
    }

    surfaceRequest?.let { request ->
        CameraXViewfinder(
            surfaceRequest = request,
            implementationMode = ImplementationMode.EMBEDDED,
            // Comes out from under black. A picture that is itself not drawn may never get going.
            modifier = Modifier.fillMaxSize().drawWithContent {
                drawContent()
                drawRect(Color.Black, alpha = 1f - pictureAlpha)
            }
        )
    }
}

/** Holds the camera and reports what it reads until cancelled. */
private suspend fun readCodes(
    provider: ProcessCameraProvider,
    lifecycleOwner: LifecycleOwner,
    onSurfaceRequest: (SurfaceRequest?) -> Unit,
    /** Called off the main thread, for every picture. */
    onPicture: () -> Unit,
    onCode: (String) -> Unit
) {
    val codes = Channel<String>(Channel.CONFLATED)
    val repeats = ScanRepeats()
    val executor = Executors.newSingleThreadExecutor()
    val analyzer: ImageAnalysis.Analyzer = QRCodeAnalyzer { text -> codes.trySend(text) }
    val aspect = AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
    val preview = Preview.Builder()
        .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
        .build()
        .also { it.setSurfaceProvider(onSurfaceRequest) }
    val analysis = ImageAnalysis.Builder()
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspect)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1280, 720),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )
                )
                .build()
        )
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
        .also {
            it.setAnalyzer(executor) { picture ->
                onPicture()
                analyzer.analyze(picture)
            }
        }
    try {
        provider.unbindAll()
        provider.bindToLifecycle(
            lifecycleOwner,
            CameraSelector.DEFAULT_BACK_CAMERA,
            preview,
            analysis
        )
        for (text in codes) {
            if (repeats.isNews(text, SystemClock.elapsedRealtime())) onCode(text)
        }
    } finally {
        provider.unbind(preview, analysis)
        onSurfaceRequest(null)
        executor.shutdown()
    }
}

/** A code is refused five minutes after it was made, so an open screen keeps showing a new one. */
private const val QR_REFRESH_MS = 60_000L

@Composable
internal fun rememberMyQrString(viewModel: ChatViewModel, nickname: String): String {
    val npub = remember { viewModel.getCurrentNpub() }
    var qrString by remember(nickname, npub) {
        mutableStateOf(viewModel.buildMyQRString(nickname, npub))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(nickname, npub, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                qrString = viewModel.buildMyQRString(nickname, npub)
                delay(QR_REFRESH_MS)
            }
        }
    }
    return qrString
}

/**
 * The camera reads the code it is held at many times a second. The same one counts again only
 * after a while: the person may have come closer, or the first try may have failed.
 */
internal class ScanRepeats {
    private var lastCode: String? = null
    private var lastAtMs = 0L

    fun isNews(code: String, nowMs: Long): Boolean {
        if (code == lastCode && nowMs - lastAtMs < REPEAT_MS) return false
        lastCode = code
        lastAtMs = nowMs
        return true
    }

    companion object {
        const val REPEAT_MS = 3_000L
    }
}

internal class QRCodeAnalyzer(
    private val onCode: (String) -> Unit
) : ImageAnalysis.Analyzer {
    private val reader = QRCodeReader()
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)
    private var yBytes = ByteArray(0)

    @ExperimentalGetImage
    override fun analyze(imageProxy: ImageProxy) {
        val text = try {
            val source = luminanceSource(imageProxy.image) ?: return
            // QR finder patterns are rotation-invariant, and PlanarYUVLuminanceSource does not rotate.
            decode(source)
        } catch (_: IllegalStateException) {
            null
        } finally {
            imageProxy.close()
        }
        if (!text.isNullOrBlank()) onCode(text)
    }

    private fun decode(source: PlanarYUVLuminanceSource): String? =
        try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: ReaderException) {
            try {
                reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), hints).text
            } catch (_: ReaderException) {
                null
            }
        }

    private fun luminanceSource(mediaImage: Image?): PlanarYUVLuminanceSource? {
        if (mediaImage == null || mediaImage.format != ImageFormat.YUV_420_888) return null
        val width = mediaImage.width
        val height = mediaImage.height
        if (width <= 0 || height <= 0) return null
        val yPlane = mediaImage.planes.firstOrNull() ?: return null

        val rect = mediaImage.cropRect
        val left = rect.left.coerceIn(0, width)
        val top = rect.top.coerceIn(0, height)
        val cropWidth = rect.right.coerceIn(0, width) - left
        val cropHeight = rect.bottom.coerceIn(0, height) - top
        if (cropWidth <= 0 || cropHeight <= 0) return null

        val buffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        if (pixelStride < 1 || rowStride.toLong() < (cropWidth - 1).toLong() * pixelStride + 1L) return null

        val firstOffset = top.toLong() * rowStride + left.toLong() * pixelStride
        val lastOffset = (top + cropHeight - 1).toLong() * rowStride +
            (left + cropWidth - 1).toLong() * pixelStride
        val size = cropWidth.toLong() * cropHeight
        if (firstOffset < 0L || lastOffset < firstOffset || lastOffset >= buffer.limit().toLong() || size > Int.MAX_VALUE) {
            return null
        }

        val needed = size.toInt()
        val out = yBytes.takeIf { it.size >= needed } ?: ByteArray(needed).also { yBytes = it }
        if (pixelStride == 1) {
            val rowBuffer = buffer.duplicate()
            if (rowStride == cropWidth) {
                // Cast to Buffer so Kotlin does not emit the API 30+ ByteBuffer.position(int) overload.
                (rowBuffer as Buffer).position(firstOffset.toInt())
                rowBuffer.get(out, 0, needed)
            } else {
                for (row in 0 until cropHeight) {
                    (rowBuffer as Buffer).position((firstOffset + row.toLong() * rowStride).toInt())
                    rowBuffer.get(out, row * cropWidth, cropWidth)
                }
            }
        } else {
            for (row in 0 until cropHeight) {
                val rowOffset = (firstOffset + row.toLong() * rowStride).toInt()
                val dstOffset = row * cropWidth
                for (col in 0 until cropWidth) {
                    out[dstOffset + col] = buffer.get(rowOffset + col * pixelStride)
                }
            }
        }
        return PlanarYUVLuminanceSource(out, cropWidth, cropHeight, 0, 0, cropWidth, cropHeight, false)
    }
}
