package com.bitchat.android.ui

import com.bitchat.android.ui.placefeed.openAppDetailsSettings
import com.bitchat.android.ui.media.isPermissionBlocked
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.Row
import android.os.SystemClock
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.set
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** QR codes always print dark-on-white, whatever the theme, so scanners can read them. */
private val QrPaper = Color.White

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerificationSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier,
    targetPeerID: String? = null,
    startsScanning: Boolean = false
) {
    if (!isPresented) return

    var selectedTab by rememberSaveable { mutableStateOf(if (startsScanning) 1 else 0) } // 0 = My Code, 1 = Scan
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val qrString = rememberMyQrString(viewModel, nickname)
    val scan by viewModel.qrScan.collectAsStateWithLifecycle()
    // Their code is read: now they need ours, and this page says how the check goes.
    val isCodeRead = scan is QrScan.Checking
    LaunchedEffect(isCodeRead) { if (isCodeRead) selectedTab = 0 }
    DisposableEffect(viewModel) { onDispose(viewModel::clearQrScan) }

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
                    1 -> ScanTabContent(scan = scan, onScan = viewModel::scanQR)
                }
            }

            // Unverify Action
            val peerID = targetPeerID
            val fingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()

            if (peerID != null) {
                val fingerprint = viewModel.getMeshPeerFingerprint(peerID)
                if (fingerprint != null && fingerprints.contains(fingerprint)) {
                    var asksToRemove by remember { mutableStateOf(false) }
                    if (asksToRemove) {
                        RemoveVerificationDialog(
                            name = viewModel.resolvePeerDisplayNameForFingerprint(peerID),
                            onConfirm = { viewModel.unverifyFingerprint(peerID) },
                            onDismiss = { asksToRemove = false }
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    PaperButton(
                        text = stringResource(R.string.verify_remove),
                        onClick = { asksToRemove = true },
                        style = PaperButtonStyle.Destructive,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PaperSpacing.Screen)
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
        if (scan != null) {
            QrScanCard(scan)
            Spacer(modifier = Modifier.height(PaperSpacing.Group))
        } else {
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (qrString.isNotBlank()) {
            QrCard(data = qrString, size = 240.dp)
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

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = stringResource(R.string.verify_my_qr_title),
            style = MaterialTheme.typography.bodyLarge,
            color = palette.inkMuted,
            textAlign = TextAlign.Center
        )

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
private fun QrScanCard(scan: QrScan, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .paperSurface(palette, PaperShapes.CardSmall, palette.card, PaperElevation.Floating)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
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

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun ScanTabContent(
    scan: QrScan?,
    onScan: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    val context = LocalContext.current
    var isBlocked by rememberSaveable { mutableStateOf(false) }
    var isCameraBroken by remember { mutableStateOf(false) }
    val permissionState = rememberPermissionState(android.Manifest.permission.CAMERA) { isGranted ->
        isBlocked = !isGranted && context.isPermissionBlocked(android.Manifest.permission.CAMERA)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = PaperSpacing.Screen),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (permissionState.status.isGranted && !isCameraBroken) {
            // Camera feed: a dark window cut into the paper.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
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
                if (scan != null) {
                    QrScanCard(
                        scan = scan,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(16.dp)
                    )
                } else {
                    Text(
                        text = stringResource(R.string.verify_scan_prompt_friend),
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.ink,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 24.dp)
                            .paperSurface(palette, PaperShapes.Pill, palette.card, PaperElevation.Floating)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        } else {
            PaperCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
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
                        Text(
                            text = stringResource(
                                when {
                                    isCameraBroken -> R.string.composer_camera_unavailable
                                    isBlocked -> R.string.composer_camera_blocked
                                    else -> R.string.verify_camera_permission
                                }
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        PaperButton(
                            text = stringResource(
                                when {
                                    isCameraBroken -> R.string.try_again
                                    isBlocked -> R.string.open_settings
                                    else -> R.string.verify_request_camera
                                }
                            ),
                            onClick = {
                                when {
                                    isCameraBroken -> isCameraBroken = false
                                    // Android no longer asks: only its settings can turn it on.
                                    isBlocked -> openAppDetailsSettings(context)
                                    else -> permissionState.launchPermissionRequest()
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

@Composable
private fun ScannerView(
    onScan: (String) -> Unit,
    onUnavailable: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val repeats = remember { ScanRepeats() }
    val cameraProviderFuture = remember { ProcessCameraProvider.getInstance(context) }
    val cameraExecutor: ExecutorService = remember { Executors.newSingleThreadExecutor() }
    val surfaceRequests = remember { MutableStateFlow<SurfaceRequest?>(null) }
    val surfaceRequest by surfaceRequests.collectAsState(initial = null)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val onCodeState = rememberUpdatedState(onScan)
    val onUnavailableState = rememberUpdatedState(onUnavailable)
    val analyzer = remember {
        QRCodeAnalyzer { text ->
            mainHandler.post {
                if (repeats.isNews(text, SystemClock.elapsedRealtime())) onCodeState.value(text)
            }
        }
    }

    DisposableEffect(Unit) {
        val executor = ContextCompat.getMainExecutor(context)
        var cameraProvider: ProcessCameraProvider? = null

        cameraProviderFuture.addListener(
            {
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider { request -> surfaceRequests.value = request }
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { it.setAnalyzer(cameraExecutor, analyzer) }

                runCatching {
                    val provider = cameraProviderFuture.get()
                    cameraProvider = provider
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis
                    )
                }.onFailure {
                    Log.w("VerificationSheet", "Failed to bind camera: ${it.message}")
                    onUnavailableState.value()
                }
            },
            executor
        )

        onDispose {
            surfaceRequests.value = null
            runCatching { cameraProvider?.unbindAll() }
            cameraExecutor.shutdown()
        }
    }

    surfaceRequest?.let { request ->
        CameraXViewfinder(
            surfaceRequest = request,
            implementationMode = ImplementationMode.EMBEDDED,
            modifier = Modifier.fillMaxSize()
        )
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

/** The code is printed on white even at night: it is an image, not a surface. */
@Composable
internal fun QrCard(data: String, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .paperSurface(LocalPaperPalette.current, PaperShapes.Card, QrPaper, PaperElevation.Floating)
            .padding(20.dp) // Quiet zone
    ) {
        QRCodeImage(data = data, size = size)
    }
}

private class QrCodeImage(val data: String, val sizePx: Int, val image: ImageBitmap)

/** The last code drawn: ours, which every page shows. Main thread only. */
private var lastQrCode: QrCodeImage? = null

@Composable
private fun QRCodeImage(data: String, size: Dp) {
    val sizePx = with(LocalDensity.current) { size.toPx().toInt() }
    // Keeps the last code on screen while the next one is drawn.
    // Remembered beyond the page too, so coming back to it does not flash an empty card.
    val bitmap by produceState(lastQrCode?.takeIf { it.data == data && it.sizePx == sizePx }?.image, data, sizePx) {
        if (value != null && lastQrCode?.image === value) return@produceState
        val image = withContext(Dispatchers.Default) { generateQrBitmap(data, sizePx)?.asImageBitmap() }
        value = image
        lastQrCode = image?.let { QrCodeImage(data, sizePx, it) }
    }
    Box(modifier = Modifier.size(size)) {
        bitmap?.let { Image(bitmap = it, contentDescription = null, modifier = Modifier.matchParentSize()) }
    }
}

private fun generateQrBitmap(data: String, sizePx: Int): Bitmap? {
    if (data.isBlank() || sizePx <= 0) return null
    return try {
        val matrix = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, sizePx, sizePx)
        bitmapFromMatrix(matrix)
    } catch (_: Exception) {
        null
    }
}

private fun bitmapFromMatrix(matrix: BitMatrix): Bitmap {
    val width = matrix.width
    val height = matrix.height
    val bitmap = createBitmap(width, height)
    for (x in 0 until width) {
        for (y in 0 until height) {
            bitmap[x, y] =
                if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    return bitmap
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
    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
    )

    @ExperimentalGetImage
    override fun analyze(imageProxy: ImageProxy) {
        val mediaImage = imageProxy.image ?: run {
            imageProxy.close()
            return
        }
        val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        scanner.process(input)
            .addOnSuccessListener { barcodes ->
                val text = barcodes.firstOrNull()?.rawValue
                if (!text.isNullOrBlank()) onCode(text)
            }
            .addOnCompleteListener { imageProxy.close() }
    }
}
