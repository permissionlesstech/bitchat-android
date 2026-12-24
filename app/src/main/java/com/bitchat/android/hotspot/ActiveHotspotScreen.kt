package com.bitchat.android.hotspot

import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.navigation.ScreenTransitions
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/** Side QR size, shared by both QR codes so they render at the same scale. */
private val QrSize = 260.dp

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
