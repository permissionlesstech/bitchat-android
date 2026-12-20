package com.bitchat.android.hotspot

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.ui.theme.BitchatTheme
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.util.UniversalApkManager
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import java.io.File

/**
 * Activity for managing Wi-Fi P2P hotspot for offline APK sharing.
 * Pure Compose implementation, no fragments.
 */
class HotspotActivity : ComponentActivity() {

    companion object {
        const val EXTRA_APK_PATH = "apk_path"
        private const val TAG = "HotspotActivity"
    }

    private val viewModel: HotspotViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Get APK path from intent
        val apkPath = intent.getStringExtra(EXTRA_APK_PATH)
        val apkFile = if (apkPath != null) {
            File(apkPath)
        } else {
            // Fallback: Try to get cached APK
            UniversalApkManager(this).getCachedApk()
        }

        if (apkFile == null || !apkFile.exists()) {
            // No APK available, show error and finish
            finish()
            return
        }

        setContent {
            BitchatTheme {
                HotspotScreen(
                    viewModel = viewModel,
                    apkFile = apkFile,
                    onClose = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Handle notification action to stop hotspot
        if (intent.action == "STOP_HOTSPOT") {
            viewModel.stopHotspot()
            finish()
        }
    }

}

/** Side QR size, shared by both QR codes so they render at the same scale. */
private val QrSize = 260.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HotspotScreen(
    viewModel: HotspotViewModel,
    apkFile: File,
    onClose: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val palette = LocalBitchatPalette.current

    Scaffold(
        containerColor = palette.paper,
        contentColor = palette.ink,
        topBar = { HotspotTopBar(onClose = onClose) }
    ) { padding ->
        Crossfade(
            targetState = state,
            label = "HotspotStateCrossfade",
            modifier = Modifier.padding(padding)
        ) { currentState ->
            when (currentState) {
                is HotspotViewModel.HotspotState.Intro -> {
                    IntroScreen(
                        onStartHotspot = { viewModel.startHotspot(apkFile) }
                    )
                }
                is HotspotViewModel.HotspotState.Starting -> {
                    LoadingScreen()
                }
                is HotspotViewModel.HotspotState.ConfirmDisconnect -> {
                    ExistingGroupConfirmation(
                        onConfirm = viewModel::confirmDisconnectAndStart,
                        onCancel = viewModel::cancelDisconnect
                    )
                }
                is HotspotViewModel.HotspotState.Active -> {
                    ActiveHotspotScreen(state = currentState)
                }
                is HotspotViewModel.HotspotState.Error -> {
                    ErrorScreen(
                        message = currentState.message,
                        onRetry = { viewModel.resetToIntro() },
                        onClose = onClose
                    )
                }
            }
        }
    }
}

/** Paper top bar: a lifted close button and the screen title in sans. */
@Composable
private fun HotspotTopBar(onClose: () -> Unit) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.paper)
            .statusBarsPadding()
            .heightIn(min = 64.dp)
            .padding(horizontal = PaperSpacing.Screen),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PaperIconButton(
            icon = Icons.Default.Close,
            contentDescription = "Close",
            onClick = onClose
        )
        Text(
            text = "Share BitChat",
            style = PaperType.title,
            color = palette.ink,
            modifier = Modifier.semantics { heading() }
        )
    }
}

@Composable
private fun ExistingGroupConfirmation(
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    PaperAlertDialog(
        onDismissRequest = onCancel,
        title = stringResource(R.string.hotspot_disconnect_title),
        text = stringResource(R.string.hotspot_disconnect_message),
        confirm = PaperDialogAction(
            text = stringResource(R.string.hotspot_disconnect_confirm),
            onClick = onConfirm
        ),
        dismiss = PaperDialogAction(
            text = stringResource(R.string.cancel),
            onClick = onCancel,
            style = PaperButtonStyle.Text
        )
    )
}

/** A soft glyph tile used as the hero of a state. */
@Composable
private fun HeroGlyph(
    icon: ImageVector,
    tint: Color = LocalBitchatPalette.current.ink,
    container: Color = LocalBitchatPalette.current.sunken,
) {
    Box(
        modifier = Modifier
            .size(72.dp)
            .background(container, RoundedCornerShape(22.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(34.dp))
    }
}

/** One numbered step: the number in a small mono disc, the instruction in sans. */
@Composable
private fun StepRow(number: Int, text: String) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(palette.sunken, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(text = number.toString(), style = PaperType.monoValue, color = palette.ink)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.ink,
            modifier = Modifier.weight(1f)
        )
    }
}

/** A list of [StepRow]s in one card, separated by inset hairlines. */
@Composable
private fun StepsGroup(title: String, steps: List<String>) {
    PaperGroup(title = title) {
        steps.forEachIndexed { index, step ->
            if (index > 0) PaperDivider(startInset = PaperSpacing.Card + 28.dp + 14.dp)
            StepRow(number = index + 1, text = step)
        }
    }
}

/** An icon beside a short title and body inside a sunken well: notes and rationale. */
@Composable
private fun NoteWell(icon: ImageVector, title: String, body: String, iconTint: Color = LocalBitchatPalette.current.ink) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.sunken, PaperShapes.CardSmall)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = palette.ink)
            Text(text = body, style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun IntroScreen(onStartHotspot: () -> Unit) {
    val palette = LocalBitchatPalette.current
    val requiredPermissions = remember { HotspotPermissions.requiredForSdk() }
    val permissionState = rememberMultiplePermissionsState(requiredPermissions) { results ->
        if (requiredPermissions.all { results[it] == true }) {
            onStartHotspot()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = PaperSpacing.Screen, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            HeroGlyph(icon = Icons.Outlined.WifiTethering)

            Text(
                text = "Offline App Sharing",
                style = MaterialTheme.typography.headlineMedium,
                color = palette.ink,
                textAlign = TextAlign.Center
            )

            StepsGroup(
                title = "How it works",
                steps = listOf(
                    "Your device creates a Wi-Fi hotspot",
                    "Others connect to your hotspot",
                    "They scan a QR code or enter a URL",
                    "BitChat downloads directly to their device",
                )
            )

            // Permission rationale (if needed)
            if (!permissionState.allPermissionsGranted && permissionState.shouldShowRationale) {
                NoteWell(
                    icon = Icons.Outlined.Info,
                    title = "Permission required",
                    body = when {
                        Build.VERSION.SDK_INT >= HotspotPermissions.ANDROID_17_API_LEVEL ->
                            "BitChat needs nearby devices and local network access to create a Wi-Fi hotspot and serve the app to connected devices."
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                            "BitChat needs nearby devices permission to create a Wi-Fi hotspot for sharing the app offline."
                        else ->
                            "BitChat needs location permission to create a Wi-Fi hotspot. This is required by Android for Wi-Fi scanning, but no location data is collected."
                    }
                )
            }

            NoteWell(
                icon = Icons.Outlined.ErrorOutline,
                title = "Note",
                body = "This will create a Wi-Fi hotspot on your device. Your current Wi-Fi connection may be interrupted.",
                iconTint = palette.accentOrange
            )
        }

        // The one action, pinned below the scrolling content.
        PaperButton(
            // Starting the hotspot is the user's action. Android will ask for the required
            // permission only when it has not already been granted.
            text = "Start Hotspot",
            onClick = {
                // Check permission before starting hotspot
                if (permissionState.allPermissionsGranted) {
                    // No permission needed or already granted
                    onStartHotspot()
                } else {
                    // Request permission (auto-start handled by onPermissionResult callback)
                    permissionState.launchMultiplePermissionRequest()
                }
            },
            leadingIcon = Icons.Default.Wifi,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PaperSpacing.Screen, vertical = PaperSpacing.Screen)
                .heightIn(min = 52.dp)
        )
    }
}

@Composable
fun InfoItem(text: String) {
    val palette = LocalBitchatPalette.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        PaperDot(color = palette.inkFaint, size = 5.dp, modifier = Modifier.padding(top = 8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted
        )
    }
}

@Composable
fun LoadingScreen() {
    val palette = LocalBitchatPalette.current
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(36.dp),
                color = palette.ink,
                trackColor = palette.sunken,
                strokeWidth = 3.dp
            )
            Text(
                text = "Starting hotspot...",
                style = MaterialTheme.typography.bodyLarge,
                color = palette.inkMuted
            )
        }
    }
}

@Composable
fun ActiveHotspotScreen(state: HotspotViewModel.HotspotState.Active) {
    val palette = LocalBitchatPalette.current
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("Wi-Fi", "Website")

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        // Status card: the hotspot is live, and how many devices have joined.
        PaperCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PaperSpacing.Screen, vertical = 8.dp),
            contentPadding = PaddingValues(PaperSpacing.Card)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(palette.accentGreen.copy(alpha = if (palette.isDark) 0.18f else 0.12f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Wifi,
                        contentDescription = null,
                        tint = palette.accentGreen,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Hotspot Active",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.ink
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PaperDot(color = palette.accentGreen, size = 6.dp)
                        MonoLabel(text = "${state.connectedPeers} device(s) connected")
                    }
                }
            }
        }

        // Tabs
        PaperSegmented(
            options = tabs.indices.toList(),
            selected = selectedTab,
            onSelect = { selectedTab = it },
            label = { tabs[it] },
            modifier = Modifier.padding(horizontal = PaperSpacing.Screen, vertical = 8.dp)
        )

        // Tab content
        when (selectedTab) {
            0 -> WifiTabContent(
                ssid = state.ssid,
                password = state.password
            )
            1 -> WebsiteTabContent(
                ipAddress = state.ipAddress,
                port = state.port
            )
        }
    }
}

/** Step heading and one line of guidance above a QR code. */
@Composable
private fun StepHeading(title: String, body: String) {
    val palette = LocalBitchatPalette.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            style = PaperType.title,
            color = palette.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * A QR code printed on a white card. The white is part of the image (scanners need the light
 * quiet zone), so it stays white at night too.
 */
@Composable
private fun QrFigure(bitmap: android.graphics.Bitmap, contentDescription: String) {
    Box(
        modifier = Modifier
            .paperCard(shape = PaperShapes.Card, color = Color.White)
            .padding(18.dp)
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = contentDescription,
            modifier = Modifier.size(QrSize)
        )
    }
}

@Composable
fun WifiTabContent(ssid: String, password: String) {
    val clipboardManager = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
    ) {
        StepHeading(
            title = "Step 1: Connect to Wi-Fi",
            body = "Have others scan this QR code to connect:"
        )

        // QR Code
        val qrSize = with(LocalDensity.current) { 280.dp.toPx().toInt() }
        val wifiQr = remember(ssid, password, qrSize) {
            QrCodeGenerator.generateWifiQr(ssid, password, qrSize)
        }

        if (wifiQr != null) {
            QrFigure(bitmap = wifiQr, contentDescription = "Wi-Fi QR Code")
        }

        PaperGroup(title = "Or enter manually") {
            CredentialRow(
                label = "Network Name (SSID)",
                value = ssid,
                onCopy = {
                    clipboardManager.setText(AnnotatedString(ssid))
                }
            )
            PaperDivider(startInset = PaperSpacing.Card)
            CredentialRow(
                label = "Password",
                value = password,
                onCopy = {
                    clipboardManager.setText(AnnotatedString(password))
                }
            )
        }
    }
}

@Composable
fun WebsiteTabContent(ipAddress: String, port: Int) {
    val url = "http://$ipAddress:$port"
    val clipboardManager = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
    ) {
        StepHeading(
            title = "Step 2: Download BitChat",
            body = "After connecting to the Wi-Fi, scan this QR code:"
        )

        // QR Code
        val qrSize = with(LocalDensity.current) { 280.dp.toPx().toInt() }
        val urlQr = remember(url, qrSize) {
            QrCodeGenerator.generateUrlQr(url, qrSize)
        }

        if (urlQr != null) {
            QrFigure(bitmap = urlQr, contentDescription = "Website URL QR Code")
        }

        // URL
        PaperGroup(title = "Or open in browser") {
            CredentialRow(
                label = "Website URL",
                value = url,
                onCopy = {
                    clipboardManager.setText(AnnotatedString(url))
                }
            )
        }

        StepsGroup(
            title = "Instructions",
            steps = listOf(
                "Make sure you're connected to the Wi-Fi network above",
                "Open a web browser on your device",
                "Visit the URL above or scan the QR code",
                "Tap 'Download BitChat'",
                "Install the downloaded APK",
            )
        )
    }
}

/** A copyable machine value inside a group: mono label, mono value, copy button. */
@Composable
private fun CredentialRow(
    label: String,
    value: String,
    onCopy: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = PaperSpacing.Card, end = 12.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            MonoLabel(text = label)
            Text(
                text = value,
                style = PaperType.monoValue.copy(fontSize = 16.sp, lineHeight = 22.sp),
                color = palette.ink
            )
        }
        PaperIconButton(
            icon = Icons.Default.ContentCopy,
            contentDescription = "Copy",
            onClick = onCopy,
            elevated = false,
            container = palette.sunken,
            iconSize = 18.dp
        )
    }
}

@Composable
fun CredentialCard(
    label: String,
    value: String,
    onCopy: () -> Unit
) {
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        CredentialRow(label = label, value = value, onCopy = onCopy)
    }
}

@Composable
fun ErrorScreen(
    message: String,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = PaperSpacing.Screen, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        HeroGlyph(
            icon = Icons.Outlined.ErrorOutline,
            tint = palette.accentRed,
            container = palette.accentRed.copy(alpha = if (palette.isDark) 0.16f else 0.10f)
        )

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = "Error",
            style = MaterialTheme.typography.headlineMedium,
            color = palette.ink
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = palette.inkMuted
        )

        Spacer(modifier = Modifier.height(32.dp))

        PaperButton(
            text = "Try Again",
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        PaperButton(
            text = "Close",
            onClick = onClose,
            style = PaperButtonStyle.Text,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
