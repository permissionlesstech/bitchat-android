package com.bitchat.android.ui.verification

import android.graphics.Bitmap
import android.os.Build
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.createBitmap
import androidx.core.graphics.set
import androidx.core.view.WindowCompat
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.LightPaperPalette
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** QR codes always print dark-on-white, whatever the theme, so scanners can read them. */
private val QrPaper = Color.White

/**
 * Your code on its card, under it what it is for. Tapping the card fills the screen with the code
 * at full brightness, for a camera that has trouble with the small one.
 */
@Composable
internal fun QrCard(
    data: String,
    nickname: String,
    modifier: Modifier = Modifier,
    size: Dp = 240.dp,
    @StringRes titleRes: Int = R.string.verify_my_qr_title
) {
    val palette = LocalPaperPalette.current
    var isEnlarged by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .paperSurface(palette, PaperShapes.Card, QrPaper, PaperElevation.Floating)
                .clip(PaperShapes.Card)
                .clickable(
                    onClickLabel = stringResource(R.string.qr_enlarge),
                    role = Role.Button
                ) { isEnlarged = true }
                .padding(20.dp) // Quiet zone
        ) {
            QrCodeImage(data = data, size = size)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.bodyLarge,
                color = palette.ink,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.qr_enlarge),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                textAlign = TextAlign.Center
            )
        }
    }
    if (isEnlarged) {
        FullScreenQrCode(
            data = data,
            nickname = nickname,
            titleRes = titleRes,
            onClose = { isEnlarged = false }
        )
    }
}

/** The code as wide as the screen on white, with the screen lit up until it is closed. */
@Composable
private fun FullScreenQrCode(
    data: String,
    nickname: String,
    @StringRes titleRes: Int,
    onClose: () -> Unit
) {
    // The page is white in every theme, so what stands on it takes the light theme's colours.
    val palette = LightPaperPalette
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        BrightWhiteWindow()
        Surface(onClick = onClose, color = QrPaper, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.safeDrawingPadding()) {
                BoxWithConstraints(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    // Leaves room for the words when the screen is wider than it is tall.
                    val side = min(maxWidth, maxHeight - 96.dp).coerceAtLeast(0.dp)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        QrCodeImage(data = data, size = side)
                        Text(
                            text = nickname,
                            style = MaterialTheme.typography.headlineSmall,
                            color = palette.ink,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 20.dp)
                        )
                        Text(
                            text = stringResource(titleRes),
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.inkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                PaperIconButton(
                    icon = PaperIcons.Close,
                    contentDescription = stringResource(R.string.cd_close),
                    onClick = onClose,
                    elevated = false,
                    tint = palette.ink,
                    container = palette.sunken,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                )
            }
        }
    }
}

/** Full brightness and no dimming for as long as the dialog's window is up. */
@Composable
private fun BrightWhiteWindow() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    SideEffect {
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                // Without this the system paints its bars black.
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        )
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
    }
}

private class DrawnQrCode(val data: String, val image: ImageBitmap)

/** The last code drawn: ours, which every page shows. Main thread only. */
private var lastQrCode: DrawnQrCode? = null

@Composable
private fun QrCodeImage(data: String, size: Dp) {
    // Keeps the last code on screen while the next one is drawn.
    // Remembered beyond the page too, so coming back to it does not flash an empty card.
    val image by produceState(lastQrCode?.takeIf { it.data == data }?.image, data) {
        if (value != null && lastQrCode?.image === value) return@produceState
        val drawn = withContext(Dispatchers.Default) { qrBitmap(data)?.asImageBitmap() }
        value = drawn
        lastQrCode = drawn?.let { DrawnQrCode(data, it) }
    }
    PaperSwap(image, Modifier.size(size)) { shown ->
        if (shown != null) {
            Image(
                bitmap = shown,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                filterQuality = FilterQuality.None // Keeps the squares sharp at any size.
            )
        }
    }
}

/** One pixel per square and no margin: whatever shows the code scales it and leaves white around it. */
private fun qrBitmap(data: String): Bitmap? {
    if (data.isBlank()) return null
    return runCatching {
        val matrix = QRCodeWriter()
            .encode(data, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
        val bitmap = createBitmap(matrix.width, matrix.height)
        for (x in 0 until matrix.width) {
            for (y in 0 until matrix.height) {
                bitmap[x, y] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
        }
        bitmap
    }.getOrNull()
}
