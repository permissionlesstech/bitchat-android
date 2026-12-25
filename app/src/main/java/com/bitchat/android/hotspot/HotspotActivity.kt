package com.bitchat.android.hotspot

import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.animation.core.updateTransition
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.Presentation
import com.bitchat.android.core.ui.component.sheet.LocalPresentation
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
import com.bitchat.android.core.ui.component.paper.PaperCallout
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperRowIconSlot
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.navigation.ScreenTransitions
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.BitchatTheme
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.util.UniversalApkManager
import com.bitchat.android.onboarding.rememberPermissionRequester
import java.io.File

/**
 * Activity for managing Wi-Fi P2P hotspot for offline APK sharing.
 * Pure Compose implementation, no fragments.
 */
class HotspotActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_APK_PATH = "apk_path"
        private const val TAG = "HotspotActivity"
    }

    private val viewModel: HotspotViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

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

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun HotspotScreen(
    viewModel: HotspotViewModel,
    apkFile: File,
    onClose: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val palette = LocalPaperPalette.current

    Scaffold(
        containerColor = palette.paper,
        contentColor = palette.ink,
        topBar = { HotspotTopBar(onClose = onClose) }
    ) { padding ->
        // Only another screen fades in. A changed detail, such as one more friend connected, stays
        // on the screen it is on, with its tab and scroll position.
        updateTransition(state, label = "HotspotState").Crossfade(
            contentKey = { it::class },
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

/** The header every page has. */
@Composable
private fun HotspotTopBar(onClose: () -> Unit) {
    CompositionLocalProvider(LocalPresentation provides Presentation.Page) {
        BitchatSheetTopBar(
            onClose = onClose,
            title = { BitchatSheetTitle(text = stringResource(R.string.hotspot_title)) }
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

/** One numbered step: a muted mono number, the instruction in sans. */
@Composable
private fun StepRow(number: Int, text: String) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier.width(PaperRowIconSlot),
            contentAlignment = Alignment.Center
        ) {
            Text(text = number.toString(), style = PaperType.monoValue, color = palette.inkMuted)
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
            if (index > 0) PaperDivider(startInset = PaperRowIconInset)
            StepRow(number = index + 1, text = step)
        }
    }
}

@Composable
fun IntroScreen(onStartHotspot: () -> Unit) {
    val palette = LocalPaperPalette.current
    val requiredPermissions = remember { HotspotPermissions.requiredForSdk() }
    val permission = rememberPermissionRequester(requiredPermissions) { granted ->
        if (granted) onStartHotspot()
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

            PaperHeroIcon(icon = PaperIcons.RadioTower)

            Text(
                text = stringResource(R.string.hotspot_intro_title),
                style = MaterialTheme.typography.headlineMedium,
                color = palette.ink,
                textAlign = TextAlign.Center
            )

            StepsGroup(
                title = stringResource(R.string.hotspot_how_title),
                steps = listOf(
                    stringResource(R.string.hotspot_how_1),
                    stringResource(R.string.hotspot_how_2),
                    stringResource(R.string.hotspot_how_3),
                    stringResource(R.string.hotspot_how_4),
                )
            )

            Column {
                // Permission rationale (if needed)
                PaperReveal(permission.wasDenied && !permission.isBlocked) {
                    HotspotPermissionCallout(Modifier.padding(bottom = PaperSpacing.Group))
                }

                PaperCallout(
                    icon = PaperIcons.CircleAlert,
                    title = stringResource(R.string.hotspot_note_title),
                    body = stringResource(R.string.hotspot_note_body),
                    iconTint = palette.accentOrange
                )
            }
        }

        // Right above the button: it is the answer to the tap on it.
        PaperReveal(permission.isBlocked) {
            HotspotPermissionCallout(
                Modifier
                    .padding(horizontal = PaperSpacing.Screen)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        // The one action, pinned below the scrolling content.
        PaperButton(
            // Starting the hotspot is the user's action. Android will ask for the required
            // permission only when it has not already been granted.
            text = stringResource(
                if (permission.isBlocked) R.string.open_settings else R.string.hotspot_start
            ),
            onClick = {
                // A refusal Android no longer asks about opens settings instead.
                if (permission.isGranted) onStartHotspot() else permission.request()
            },
            leadingIcon = if (permission.isBlocked) null else PaperIcons.Wifi,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PaperSpacing.Screen, vertical = PaperSpacing.Screen)
                .heightIn(min = 52.dp)
        )
    }
}

/** Why the hotspot needs the permission that is missing. */
@Composable
private fun HotspotPermissionCallout(modifier: Modifier = Modifier) {
    PaperCallout(
        icon = PaperIcons.Info,
        title = stringResource(R.string.hotspot_permission_title),
        iconTint = LocalPaperPalette.current.ink,
        body = stringResource(
            when {
                Build.VERSION.SDK_INT >= HotspotPermissions.ANDROID_17_API_LEVEL ->
                    R.string.hotspot_permission_nearby_and_network
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> R.string.hotspot_permission_nearby
                else -> R.string.hotspot_permission_location
            }
        ),
        modifier = modifier
    )
}

@Composable
fun LoadingScreen() {
    val palette = LocalPaperPalette.current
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
                text = stringResource(R.string.hotspot_starting),
                style = MaterialTheme.typography.bodyLarge,
                color = palette.inkMuted
            )
        }
    }
}

@Composable
fun ActiveHotspotScreen(state: HotspotViewModel.HotspotState.Active) {
    val palette = LocalPaperPalette.current
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    val tabs = listOf(stringResource(R.string.hotspot_tab_wifi), stringResource(R.string.hotspot_tab_website))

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
                PaperRowIcon(icon = PaperIcons.Wifi, tint = palette.accentGreen)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.hotspot_active),
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.ink
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PaperDot(color = palette.accentGreen, size = 6.dp)
                        MonoLabel(
                            text = "${stringResource(R.string.debug_connected_devices)}: ${state.connectedPeers}"
                        )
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

        // Tab content, coming from the side its tab is on.
        val layoutDirection = LocalLayoutDirection.current
        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                val towardEnd = if (targetState > initialState) 1 else -1
                val side = towardEnd * ScreenTransitions.directionSign(layoutDirection)
                (fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                    slideInHorizontally(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)) {
                        side * it / 6
                    }) togetherWith fadeOut(tween(BitchatMotion.QUICK_MS))
            },
            label = "hotspotTab"
        ) { tab ->
            when (tab) {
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
}

/** Step heading and one line of guidance above a QR code. */
@Composable
private fun StepHeading(title: String, body: String) {
    val palette = LocalPaperPalette.current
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
            title = stringResource(R.string.hotspot_step_1_title),
            body = stringResource(R.string.hotspot_step_1_body)
        )

        // QR Code
        val qrSize = with(LocalDensity.current) { 280.dp.toPx().toInt() }
        val wifiQr = remember(ssid, password, qrSize) {
            QrCodeGenerator.generateWifiQr(ssid, password, qrSize)
        }

        if (wifiQr != null) {
            QrFigure(bitmap = wifiQr, contentDescription = stringResource(R.string.cd_hotspot_wifi_qr))
        }

        PaperGroup(title = stringResource(R.string.hotspot_enter_manually)) {
            CredentialRow(
                label = stringResource(R.string.hotspot_ssid),
                value = ssid,
                onCopy = {
                    clipboardManager.setText(AnnotatedString(ssid))
                }
            )
            PaperDivider(startInset = PaperSpacing.Card)
            CredentialRow(
                label = stringResource(R.string.channel_password_hint),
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
            title = stringResource(R.string.hotspot_step_2_title),
            body = stringResource(R.string.hotspot_step_2_body)
        )

        // QR Code
        val qrSize = with(LocalDensity.current) { 280.dp.toPx().toInt() }
        val urlQr = remember(url, qrSize) {
            QrCodeGenerator.generateUrlQr(url, qrSize)
        }

        if (urlQr != null) {
            QrFigure(bitmap = urlQr, contentDescription = stringResource(R.string.cd_hotspot_url_qr))
        }

        // URL
        PaperGroup(title = stringResource(R.string.hotspot_open_in_browser)) {
            CredentialRow(
                label = stringResource(R.string.hotspot_url),
                value = url,
                onCopy = {
                    clipboardManager.setText(AnnotatedString(url))
                }
            )
        }

        StepsGroup(
            title = stringResource(R.string.hotspot_instructions_title),
            steps = listOf(
                stringResource(R.string.hotspot_instructions_1),
                stringResource(R.string.hotspot_instructions_2),
                stringResource(R.string.hotspot_instructions_3),
                stringResource(R.string.hotspot_instructions_4),
                stringResource(R.string.hotspot_instructions_5),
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
    val palette = LocalPaperPalette.current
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
            icon = PaperIcons.Copy,
            contentDescription = stringResource(R.string.fingerprint_copy),
            onClick = onCopy,
            flat = true,
            iconSize = 21.dp
        )
    }
}

@Composable
fun ErrorScreen(
    @StringRes message: Int,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = PaperSpacing.Screen, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        PaperHeroIcon(icon = PaperIcons.CircleAlert, tint = palette.accentRed)

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.hotspot_error_title),
            style = MaterialTheme.typography.headlineMedium,
            color = palette.ink
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = palette.inkMuted
        )

        Spacer(modifier = Modifier.height(32.dp))

        PaperButton(
            text = stringResource(R.string.try_again),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        PaperButton(
            text = stringResource(R.string.close_plain),
            onClick = onClose,
            style = PaperButtonStyle.Text,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
