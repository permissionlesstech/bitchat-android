package com.bitchat.android.ui.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatTextButton
import com.bitchat.android.core.ui.component.polished.BitchatTonalButton
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedRowDividerInsetWithIcon
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.polished.StatusPill
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.onboarding.PermissionManager
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.ui.BitchatSegmentedControl
import com.bitchat.android.ui.SettingsSwitchRow
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.util.DistributionInfoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// MARK: - Debug sheet building blocks
//
// The debug sheet uses the same grouped cards as Settings, but stays dense: values, IDs, hex
// and counters are set in Geist Mono so they scan as data; labels stay in the sans UI face.

/** Mono text style for debug values (IDs, addresses, counters, hex). */
@Composable
internal fun debugMonoStyle(): TextStyle =
    MaterialTheme.typography.bodySmall.copy(fontFamily = BitchatMonoFontFamily)

/** Smaller mono style for dense lists (console lines, legends, axes). */
@Composable
internal fun debugMonoSmallStyle(): TextStyle =
    MaterialTheme.typography.labelSmall.copy(fontFamily = BitchatMonoFontFamily, fontWeight = FontWeight.Normal)

/** Slider colours for tuning rows: brand thumb and track, tick marks hidden (they crowd at 30+ steps). */
@Composable
internal fun debugSliderColors(): SliderColors {
    val colorScheme = MaterialTheme.colorScheme
    return SliderDefaults.colors(
        thumbColor = colorScheme.primary,
        activeTrackColor = colorScheme.primary,
        inactiveTrackColor = colorScheme.surfaceContainerHighest,
        activeTickColor = Color.Transparent,
        inactiveTickColor = Color.Transparent,
    )
}

/** A labelled slider inside a grouped card: label left, mono value right, slider beneath. */
@Composable
internal fun DebugSliderRow(
    label: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (valueText.isNotEmpty()) {
                Spacer(Modifier.width(12.dp))
                Text(valueText, style = debugMonoStyle(), color = colorScheme.onSurfaceVariant)
            }
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            colors = debugSliderColors()
        )
    }
}

/** Muted explanatory or status line inside a card, aligned with row text. */
@Composable
private fun DebugCardNote(text: String, mono: Boolean = false, start: androidx.compose.ui.unit.Dp = 16.dp) {
    Text(
        text = text,
        style = if (mono) debugMonoStyle() else MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = start, end = 16.dp, top = 10.dp, bottom = 10.dp)
    )
}

/** Label above a mono value; wraps long values such as certificate fingerprints. */
@Composable
private fun DistributionInfoRow(label: String, value: String) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = colorScheme.onSurfaceVariant)
        Text(value, style = debugMonoStyle(), color = colorScheme.onSurface)
    }
}

/** One device row: mono identity line, muted details, one trailing text action. */
@Composable
private fun DebugDeviceRow(
    title: String,
    detail: String,
    actionText: String,
    actionColor: Color,
    onAction: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = debugMonoStyle(), color = colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colorScheme.onSurfaceVariant)
        }
        BitchatTextButton(text = actionText, onClick = onAction, color = actionColor)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MeshTopologySection(
    localPeerID: String? = null,
    blePeerIDs: Set<String> = emptySet(),
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val graphService = remember { MeshGraphService.getInstance() }
    val snapshot by graphService.graphState.collectAsState()
    val wifiAwareConnected by com.bitchat.android.wifiaware.WifiAwareController.connectedPeers.collectAsState()
    val wifiAwarePeerIDs = remember(wifiAwareConnected) { wifiAwareConnected.keys.toSet() }

    GroupedSection(title = "Mesh topology") {
        val nodes = snapshot.nodes
        val edges = snapshot.edges
        if (nodes.isEmpty()) {
            GroupedRow(
                title = "No gossip yet",
                titleColor = colorScheme.onSurfaceVariant,
                leading = { IconTile(icon = Icons.Filled.SettingsEthernet, color = palette.textTertiary) }
            )
        } else {
            ForceDirectedMeshGraph(
                nodes = nodes,
                edges = edges,
                wifiAwarePeerIDs = wifiAwarePeerIDs,
                blePeerIDs = blePeerIDs,
                localPeerID = localPeerID,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
                    .height(300.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.inputSurface)
            )

            // Flexible peer list
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                nodes.forEach { node ->
                    val label = "${node.peerID.take(8)} • ${node.nickname ?: "Unknown"}"
                    Text(text = label, style = debugMonoSmallStyle(), color = colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun DistributionInfoSection(info: DistributionInfoProvider.DistributionInfo?) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme

    GroupedSection(title = "Distribution info") {
        if (info == null) {
            DebugCardNote("Inspecting installed package…")
        } else {
            val rows = buildList {
                add("Install source" to info.installSource)
                info.installerPackage?.let { add("Installer package" to it) }
                add("Package format" to info.packageFormat)
                add("APK architecture" to info.architecture)
                add("Sharing source" to info.sharingSource)
                add("Version" to "${info.versionName} (${info.versionCode})")
                add("Signing channel" to info.signingChannel)
                add("Certificate SHA-256" to (info.certificateSha256 ?: "Unavailable"))
            }
            rows.forEachIndexed { index, (label, value) ->
                if (index > 0) GroupedDivider()
                DistributionInfoRow(label, value)
            }

            if (info.certificateSha256 != null) {
                GroupedDivider()
                GroupedRow(
                    title = "Copy certificate fingerprint",
                    titleColor = colorScheme.primary,
                    leading = { IconTile(icon = Icons.Filled.ContentCopy, color = colorScheme.primary) },
                    onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText(
                                "BitChat signing certificate SHA-256",
                                info.certificateSha256
                            )
                        )
                        Toast.makeText(context, "Certificate fingerprint copied", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }
}

private enum class GraphMode { OVERALL, PER_DEVICE, PER_PEER }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DebugSettingsSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    meshService: BluetoothMeshService
) {
    val colorScheme = MaterialTheme.colorScheme
    val bitchatPalette = LocalBitchatPalette.current
    val manager = remember { DebugSettingsManager.getInstance() }

    val verboseLogging by manager.verboseLoggingEnabled.collectAsState()
    val gattServerEnabled by manager.gattServerEnabled.collectAsState()
    val gattClientEnabled by manager.gattClientEnabled.collectAsState()
    val packetRelayed by manager.packetRelayEnabled.collectAsState()
    val maxOverall by manager.maxConnectionsOverall.collectAsState()
    val maxServer by manager.maxServerConnections.collectAsState()
    val maxClient by manager.maxClientConnections.collectAsState()
    val debugMessages by manager.debugMessages.collectAsState()
    val scanResults by manager.scanResults.collectAsState()
    val connectedDevices by manager.connectedDevices.collectAsState()
    val relayStats by manager.relayStats.collectAsState()
    val seenCapacity by manager.seenPacketCapacity.collectAsState()
    val gcsMaxBytes by manager.gcsMaxBytes.collectAsState()
    val gcsFpr by manager.gcsFprPercent.collectAsState()
    val context = LocalContext.current
    var distributionInfo by remember {
        mutableStateOf<DistributionInfoProvider.DistributionInfo?>(null)
    }

    val bleEnabled by manager.bleEnabled.collectAsState()
    val wifiAwareEnabled by manager.wifiAwareEnabled.collectAsState()
    val wifiAwareVerbose by manager.wifiAwareVerbose.collectAsState()

    // Onboarding only asks for these when the toggle is already on, and it defaults to off,
    // so enabling from here has to request them or the controller never starts.
    val wifiAwarePermissions = remember { PermissionManager(context).wifiAwarePermissions() }
    val wifiAwarePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // Check live state, not the result map — already-held permissions are filtered out
        // before launching. Only NEARBY_WIFI_DEVICES blocks startup; the other is defensive.
        val nearbyPermission = android.Manifest.permission.NEARBY_WIFI_DEVICES
        val nearbyGranted = nearbyPermission !in wifiAwarePermissions ||
            ContextCompat.checkSelfPermission(context, nearbyPermission) ==
                PackageManager.PERMISSION_GRANTED
        if (nearbyGranted) {
            manager.setWifiAwareEnabled(true)
        } else {
            manager.addDebugMessage(
                DebugMessage.SystemMessage("Wi‑Fi Aware needs the Nearby devices permission")
            )
        }
    }
    val enableWifiAware: () -> Unit = {
        val missing = wifiAwarePermissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            manager.setWifiAwareEnabled(true)
        } else {
            wifiAwarePermissionLauncher.launch(missing.toTypedArray())
        }
    }
    val wifiAwareDiscovered by manager.wifiAwareDiscovered.collectAsState()
    val wifiAwareConnected by manager.wifiAwareConnected.collectAsState()
    val wifiAwareSupported by com.bitchat.android.wifiaware.WifiAwareController.supported.collectAsState()
    val wifiAwareAvailable by com.bitchat.android.wifiaware.WifiAwareController.available.collectAsState()
    val wifiAwareSupportStatus by com.bitchat.android.wifiaware.WifiAwareController.supportStatus.collectAsState()
    // Persistent notification is now controlled solely by MeshServicePreferences.isBackgroundEnabled
    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 0.95f else 0f,
        label = "topBarAlpha"
    )

    // Push live connected devices from mesh service whenever sheet is visible
    LaunchedEffect(isPresented) {
        if (isPresented) {
            // Poll device list periodically for now (TODO: add callbacks)
            while (true) {
                val entries = meshService.connectionManager.getConnectedDeviceEntries()
                val mapping = meshService.getDeviceAddressToPeerMapping()
                val peers = mapping.values.toSet()
                val nicknames = meshService.getPeerNicknames()
                val directMap = peers.associateWith { pid -> meshService.getPeerInfo(pid)?.isDirectConnection == true }
                val devices = entries.map { (address, isClient, rssi) ->
                    val pid = mapping[address]
                    com.bitchat.android.ui.debug.ConnectedDevice(
                        deviceAddress = address,
                        peerID = pid,
                        nickname = pid?.let { nicknames[it] },
                        rssi = rssi,
                        connectionType = if (isClient) ConnectionType.GATT_CLIENT else ConnectionType.GATT_SERVER,
                        isDirectConnection = pid?.let { directMap[it] } ?: false
                    )
                }
                manager.updateConnectedDevices(devices)
                // Also surface Wi‑Fi Aware status
                try {
                    val ctrl = com.bitchat.android.wifiaware.WifiAwareController
                    val known = ctrl.knownPeers.value
                    val discovered = ctrl.discoveredPeers.value
                    val discoveredMap = discovered.associateWith { pid -> known[pid] ?: "" }
                    manager.updateWifiAwareDiscovered(discoveredMap)
                    manager.updateWifiAwareConnected(ctrl.connectedPeers.value)
                } catch (_: Exception) { }
                kotlinx.coroutines.delay(1000)
            }
        }
    }

    LaunchedEffect(isPresented) {
        if (isPresented) {
            distributionInfo = withContext(Dispatchers.IO) {
                runCatching { DistributionInfoProvider.inspect(context) }.getOrNull()
            }
        }
    }

    val scope = rememberCoroutineScope()

    if (!isPresented) return

    BitchatBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        // Mark debug sheet visible/invisible to gate heavy work
        LaunchedEffect(Unit) { DebugSettingsManager.getInstance().setDebugSheetVisible(true) }
        DisposableEffect(Unit) {
            onDispose { DebugSettingsManager.getInstance().setDebugSheetVisible(false) }
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(top = 72.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                item {
                    Text(
                        text = stringResource(R.string.debug_tools_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
                item {
                    DistributionInfoSection(distributionInfo)
                }
                item {
                    SpamFilterDebugSection()
                }
                // Verbose logging toggle
                item {
                    GroupedSection(footer = stringResource(R.string.debug_verbose_hint)) {
                        SettingsSwitchRow(
                            icon = Icons.Filled.SettingsEthernet,
                            tileColor = colorScheme.primary,
                            title = stringResource(R.string.debug_verbose_logging),
                            checked = verboseLogging,
                            onCheckedChange = { manager.setVerboseLoggingEnabled(it) }
                        )
                    }
                }

                // Mesh topology visualization (below verbose logging)
                item {
                    val blePeerIDs = remember(connectedDevices) {
                        connectedDevices.mapNotNull { it.peerID }.toSet()
                    }
                    MeshTopologySection(
                        localPeerID = meshService.myPeerID,
                        blePeerIDs = blePeerIDs,
                    )
                }

                // GATT controls
                item {
                    val serverCount = connectedDevices.count { it.connectionType == ConnectionType.GATT_SERVER }
                    val clientCount = connectedDevices.count { it.connectionType == ConnectionType.GATT_CLIENT }
                    val overallCount = connectedDevices.size
                    GroupedSection(
                        title = stringResource(R.string.debug_bluetooth_roles),
                        footer = stringResource(R.string.debug_roles_hint)
                    ) {
                        SettingsSwitchRow(
                            icon = Icons.Filled.Bluetooth,
                            tileColor = bitchatPalette.link,
                            title = stringResource(R.string.debug_gatt_server),
                            subtitle = stringResource(R.string.debug_connections_fmt, serverCount, maxServer),
                            checked = gattServerEnabled,
                            onCheckedChange = {
                                manager.setGattServerEnabled(it)
                                scope.launch {
                                    if (it) meshService.connectionManager.startServer() else meshService.connectionManager.stopServer()
                                }
                            }
                        )
                        DebugSliderRow(
                            label = stringResource(R.string.debug_max_server),
                            valueText = maxServer.toString(),
                            value = maxServer.toFloat(),
                            onValueChange = { manager.setMaxServerConnections(it.toInt().coerceAtLeast(1)) },
                            valueRange = 1f..32f,
                            steps = 30
                        )
                        GroupedDivider()
                        SettingsSwitchRow(
                            icon = Icons.Filled.Bluetooth,
                            tileColor = bitchatPalette.link,
                            title = stringResource(R.string.debug_gatt_client),
                            subtitle = stringResource(R.string.debug_connections_fmt, clientCount, maxClient),
                            checked = gattClientEnabled,
                            onCheckedChange = {
                                manager.setGattClientEnabled(it)
                                scope.launch {
                                    if (it) meshService.connectionManager.startClient() else meshService.connectionManager.stopClient()
                                }
                            }
                        )
                        DebugSliderRow(
                            label = stringResource(R.string.debug_max_client),
                            valueText = maxClient.toString(),
                            value = maxClient.toFloat(),
                            onValueChange = { manager.setMaxClientConnections(it.toInt().coerceAtLeast(1)) },
                            valueRange = 1f..32f,
                            steps = 30
                        )
                        GroupedDivider()
                        DebugSliderRow(
                            label = stringResource(R.string.debug_max_overall),
                            valueText = stringResource(R.string.debug_overall_connections_fmt, overallCount, maxOverall),
                            value = maxOverall.toFloat(),
                            onValueChange = { manager.setMaxConnectionsOverall(it.toInt().coerceAtLeast(1)) },
                            valueRange = 1f..32f,
                            steps = 30
                        )
                    }
                }

                // Transport toggles (BLE + Wi‑Fi Aware)
                item {
                    GroupedSection(title = "Transports") {
                        SettingsSwitchRow(
                            icon = Icons.Filled.Bluetooth,
                            tileColor = bitchatPalette.link,
                            title = "BLE",
                            checked = bleEnabled,
                            onCheckedChange = { manager.setBleEnabled(it) }
                        )
                        GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
                        SettingsSwitchRow(
                            icon = Icons.Filled.Wifi,
                            tileColor = bitchatPalette.accentPurple,
                            title = "Wi‑Fi Aware",
                            subtitle = when {
                                !wifiAwareSupported -> "unsupported"
                                wifiAwareAvailable -> "available"
                                else -> "unavailable"
                            },
                            checked = wifiAwareEnabled && wifiAwareSupported,
                            enabled = wifiAwareSupported,
                            onCheckedChange = { on ->
                                if (on) enableWifiAware() else manager.setWifiAwareEnabled(false)
                            }
                        )
                        GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
                        SettingsSwitchRow(
                            icon = Icons.Filled.BugReport,
                            tileColor = colorScheme.onSurfaceVariant,
                            title = "Wi‑Fi Aware verbose logging",
                            checked = wifiAwareVerbose,
                            onCheckedChange = { manager.setWifiAwareVerbose(it) }
                        )
                    }
                }

                // Packet relay controls and stats
                item {
                    // Persistent notification is controlled by About sheet (MeshServicePreferences.isBackgroundEnabled)
                    var graphMode by rememberSaveable { mutableStateOf(GraphMode.OVERALL) }
                    val perDeviceIncoming by manager.perDeviceIncomingLastSecond.collectAsState()
                    val perPeerIncoming by manager.perPeerIncomingLastSecond.collectAsState()
                    val perDeviceOutgoing by manager.perDeviceOutgoingLastSecond.collectAsState()
                    val perPeerOutgoing by manager.perPeerOutgoingLastSecond.collectAsState()
                    val perDeviceIncoming1m by manager.perDeviceIncomingLastMinute.collectAsState()
                    val perDeviceOutgoing1m by manager.perDeviceOutgoingLastMinute.collectAsState()
                    val perPeerIncoming1m by manager.perPeerIncomingLastMinute.collectAsState()
                    val perPeerOutgoing1m by manager.perPeerOutgoingLastMinute.collectAsState()
                    val perDeviceIncomingTotal by manager.perDeviceIncomingTotal.collectAsState()
                    val perDeviceOutgoingTotal by manager.perDeviceOutgoingTotal.collectAsState()
                    val perPeerIncomingTotal by manager.perPeerIncomingTotal.collectAsState()
                    val perPeerOutgoingTotal by manager.perPeerOutgoingTotal.collectAsState()
                    val nicknameMap = remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
                    val devicePeerMap = remember { mutableStateOf<Map<String, String>>(emptyMap()) }
                    LaunchedEffect(Unit) {
                        try { nicknameMap.value = meshService.getPeerNicknames() } catch (_: Exception) { }
                        // Try to fetch device->peer map periodically for legend resolution
                        while (isPresented) {
                            try { devicePeerMap.value = meshService.getDeviceAddressToPeerMapping() } catch (_: Exception) { }
                            kotlinx.coroutines.delay(1000)
                        }
                    }

                    // Time series state
                    var overallSeriesIncoming by rememberSaveable { mutableStateOf(List(60) { 0f }) }
                    var overallSeriesOutgoing by rememberSaveable { mutableStateOf(List(60) { 0f }) }
                    var stackedKeysIncoming by rememberSaveable { mutableStateOf(listOf<String>()) }
                    var stackedKeysOutgoing by rememberSaveable { mutableStateOf(listOf<String>()) }
                    var stackedSeriesIncoming by rememberSaveable { mutableStateOf<Map<String, List<Float>>>(emptyMap()) }
                    var stackedSeriesOutgoing by rememberSaveable { mutableStateOf<Map<String, List<Float>>>(emptyMap()) }
                    var highlightedKey by rememberSaveable { mutableStateOf<String?>(null) }

                    // Series colours for the stacked legend: theme accents first, then a stable
                    // hue per key once those run out.
                    val seriesPalette = listOf(
                        colorScheme.primary,
                        bitchatPalette.link,
                        bitchatPalette.accentOrange,
                        colorScheme.error,
                        bitchatPalette.accentPurple,
                    )
                    val colorForKey = remember { mutableStateMapOf<String, Color>() }
                    fun stableColorFor(key: String): Color {
                        // Deterministic fallback color based on key hash using HSV palette
                        val h = (key.hashCode().toUInt().toInt() and 0x7FFFFFFF) % 360
                        return Color.hsv(h.toFloat(), 0.65f, 0.95f)
                    }
                    // Ensure colors are assigned for current keys before drawing
                    fun ensureColors(keys: List<String>) {
                        keys.forEachIndexed { idx, k ->
                            colorForKey.putIfAbsent(k, seriesPalette.getOrNull(idx) ?: stableColorFor(k))
                        }
                    }

                    LaunchedEffect(isPresented, graphMode) {
                        while (isPresented) {
                            when (graphMode) {
                                GraphMode.OVERALL -> {
                                    val sIn = relayStats.lastSecondIncoming.toFloat()
                                    val sOut = relayStats.lastSecondOutgoing.toFloat()
                                    overallSeriesIncoming = (overallSeriesIncoming + sIn).takeLast(60)
                                    overallSeriesOutgoing = (overallSeriesOutgoing + sOut).takeLast(60)
                                }
                                GraphMode.PER_DEVICE -> {
                                    val snapshotIn = perDeviceIncoming
                                    val snapshotOut = perDeviceOutgoing
                                    fun advance(base: Map<String, List<Float>>, snap: Map<String, Int>): Map<String, List<Float>> {
                                        val next = mutableMapOf<String, List<Float>>()
                                        val union = (base.keys + snap.keys).toSet()
                                        union.forEach { k ->
                                            val prev = base[k] ?: List(60) { 0f }
                                            val s = (snap[k] ?: 0).toFloat()
                                            next[k] = (prev + s).takeLast(60)
                                        }
                                        return next
                                    }
                                    // Advance and prune fully-stale series (all-zero in visible window)
                                    stackedSeriesIncoming = advance(stackedSeriesIncoming, snapshotIn).filterValues { series -> series.any { it != 0f } }
                                    stackedSeriesOutgoing = advance(stackedSeriesOutgoing, snapshotOut).filterValues { series -> series.any { it != 0f } }
                                    stackedKeysIncoming = stackedSeriesIncoming.keys.sorted()
                                    stackedKeysOutgoing = stackedSeriesOutgoing.keys.sorted()
                                }
                                GraphMode.PER_PEER -> {
                                    val snapshotIn = perPeerIncoming
                                    val snapshotOut = perPeerOutgoing
                                    fun advance(base: Map<String, List<Float>>, snap: Map<String, Int>): Map<String, List<Float>> {
                                        val next = mutableMapOf<String, List<Float>>()
                                        val union = (base.keys + snap.keys).toSet()
                                        union.forEach { k ->
                                            val prev = base[k] ?: List(60) { 0f }
                                            val s = (snap[k] ?: 0).toFloat()
                                            next[k] = (prev + s).takeLast(60)
                                        }
                                        return next
                                    }
                                    stackedSeriesIncoming = advance(stackedSeriesIncoming, snapshotIn).filterValues { series -> series.any { it != 0f } }
                                    stackedSeriesOutgoing = advance(stackedSeriesOutgoing, snapshotOut).filterValues { series -> series.any { it != 0f } }
                                    stackedKeysIncoming = stackedSeriesIncoming.keys.sorted()
                                    stackedKeysOutgoing = stackedSeriesOutgoing.keys.sorted()
                                }
                            }
                            kotlinx.coroutines.delay(1000)
                        }
                    }

                    val legendTitleFor: (String) -> String = { key ->
                        when (graphMode) {
                            GraphMode.PER_PEER -> {
                                val nick = nicknameMap.value[key]
                                val prefix = key.take(6)
                                if (!nick.isNullOrBlank()) "$nick ($prefix)" else prefix
                            }
                            GraphMode.PER_DEVICE -> {
                                val device = key
                                val pid = connectedDevices.firstOrNull { it.deviceAddress == device }?.peerID
                                    ?: devicePeerMap.value[device]
                                if (pid != null) {
                                    val nick = nicknameMap.value[pid]
                                    val prefix = pid.take(6)
                                    "$device (${if (!nick.isNullOrBlank()) "$nick ($prefix)" else prefix})"
                                } else device
                            }
                            else -> key
                        }
                    }

                    GroupedSection {
                        SettingsSwitchRow(
                            icon = Icons.Filled.PowerSettingsNew,
                            tileColor = bitchatPalette.accentOrange,
                            title = stringResource(R.string.debug_packet_relay),
                            checked = packetRelayed,
                            onCheckedChange = { manager.setPacketRelayEnabled(it) }
                        )
                        GroupedDivider()
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Mode selector: overall vs per-connection vs per-peer
                            BitchatSegmentedControl(
                                options = listOf("Overall", "Per Device", "Per Peer"),
                                selectedIndex = graphMode.ordinal,
                                onSelect = { graphMode = GraphMode.entries[it] },
                                modifier = Modifier.fillMaxWidth()
                            )

                            Spacer(Modifier.height(4.dp))
                            RelayDirectionHeader(
                                title = "Incoming",
                                stats = "${relayStats.lastSecondIncoming}/s • ${relayStats.lastMinuteIncoming}/m • ${relayStats.last15MinuteIncoming}/15m • total ${relayStats.totalIncomingCount}"
                            )
                            DrawGraphBlock(
                                title = "Incoming",
                                stackedKeys = stackedKeysIncoming,
                                stackedSeries = stackedSeriesIncoming,
                                overallSeries = if (graphMode == GraphMode.OVERALL) overallSeriesIncoming else null,
                                graphMode = graphMode,
                                highlightedKey = highlightedKey,
                                onToggleHighlight = { key -> highlightedKey = if (highlightedKey == key) null else key },
                                ensureColors = { keys -> ensureColors(keys) },
                                colorForKey = { k -> colorForKey[k] ?: stableColorFor(k) },
                                legendTitleFor = legendTitleFor,
                                legendMetricsFor = { key ->
                                    when (graphMode) {
                                        GraphMode.PER_PEER -> {
                                            val s = perPeerIncoming[key] ?: 0
                                            val m = perPeerIncoming1m[key] ?: 0
                                            val t = (perPeerIncomingTotal[key] ?: 0L)
                                            "${s}/s • ${m}/m • total ${t}"
                                        }
                                        GraphMode.PER_DEVICE -> {
                                            val s = perDeviceIncoming[key] ?: 0
                                            val m = perDeviceIncoming1m[key] ?: 0
                                            val t = (perDeviceIncomingTotal[key] ?: 0L)
                                            "${s}/s • ${m}/m • total ${t}"
                                        }
                                        else -> ""
                                    }
                                }
                            )

                            Spacer(Modifier.height(8.dp))
                            RelayDirectionHeader(
                                title = "Outgoing",
                                stats = "${relayStats.lastSecondOutgoing}/s • ${relayStats.lastMinuteOutgoing}/m • ${relayStats.last15MinuteOutgoing}/15m • total ${relayStats.totalOutgoingCount}"
                            )
                            DrawGraphBlock(
                                title = "Outgoing",
                                stackedKeys = stackedKeysOutgoing,
                                stackedSeries = stackedSeriesOutgoing,
                                overallSeries = if (graphMode == GraphMode.OVERALL) overallSeriesOutgoing else null,
                                graphMode = graphMode,
                                highlightedKey = highlightedKey,
                                onToggleHighlight = { key -> highlightedKey = if (highlightedKey == key) null else key },
                                ensureColors = { keys -> ensureColors(keys) },
                                colorForKey = { k -> colorForKey[k] ?: stableColorFor(k) },
                                legendTitleFor = legendTitleFor,
                                legendMetricsFor = { key ->
                                    when (graphMode) {
                                        GraphMode.PER_PEER -> {
                                            val s = perPeerOutgoing[key] ?: 0
                                            val m = perPeerOutgoing1m[key] ?: 0
                                            val t = (perPeerOutgoingTotal[key] ?: 0L)
                                            "${s}/s • ${m}/m • total ${t}"
                                        }
                                        GraphMode.PER_DEVICE -> {
                                            val s = perDeviceOutgoing[key] ?: 0
                                            val m = perDeviceOutgoing1m[key] ?: 0
                                            val t = (perDeviceOutgoingTotal[key] ?: 0L)
                                            "${s}/s • ${m}/m • total ${t}"
                                        }
                                        else -> ""
                                    }
                                }
                            )
                        }
                    }
                }

                // Wi‑Fi Aware controls and status
                item {
                    val running by com.bitchat.android.wifiaware.WifiAwareController.running.collectAsState()
                    val wifiStatusText = when {
                        !wifiAwareSupported -> "unsupported"
                        running -> "running"
                        !wifiAwareAvailable -> "unavailable"
                        else -> "stopped"
                    }
                    GroupedSection(
                        title = "Wi‑Fi Aware",
                        footer = if (!wifiAwareSupported) {
                            wifiAwareSupportStatus?.reason ?: "Wi-Fi Aware is not supported on this device"
                        } else {
                            null
                        },
                        titleTrailing = {
                            StatusPill(
                                text = wifiStatusText,
                                color = if (running) colorScheme.primary else colorScheme.onSurfaceVariant
                            )
                        }
                    ) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BitchatTonalButton(text = "Start", onClick = enableWifiAware, enabled = wifiAwareSupported)
                            BitchatTonalButton(text = "Stop", onClick = { manager.setWifiAwareEnabled(false) })
                            BitchatTonalButton(
                                text = "Announce",
                                onClick = { com.bitchat.android.wifiaware.WifiAwareController.getService()?.sendBroadcastAnnounce() },
                                enabled = running
                            )
                        }
                        GroupedDivider()
                        DebugListHeader(title = "Discovered", count = wifiAwareDiscovered.size)
                        if (wifiAwareDiscovered.isEmpty()) {
                            DebugCardNote("No discoveries yet")
                        } else {
                            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
                                wifiAwareDiscovered.entries.take(50).forEach { (peer, nick) ->
                                    Text(
                                        "${if (nick.isBlank()) peer.take(8) + "…" else nick} (${peer.take(8)}…)",
                                        style = debugMonoStyle(),
                                        color = colorScheme.onSurface
                                    )
                                }
                            }
                        }
                        GroupedDivider()
                        DebugListHeader(title = "Connected", count = wifiAwareConnected.size)
                        if (wifiAwareConnected.isEmpty()) {
                            DebugCardNote("No active sockets")
                        } else {
                            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
                                wifiAwareConnected.entries.take(50).forEach { (peer, ip) ->
                                    Text("${peer.take(8)}… @ $ip", style = debugMonoStyle(), color = colorScheme.onSurface)
                                }
                            }
                        }
                    }
                }

                // Sync settings
                item {
                    val p = remember(gcsFpr) { com.bitchat.android.sync.GCSFilter.deriveP(gcsFpr / 100.0) }
                    val nmax = remember(gcsFpr, gcsMaxBytes) { com.bitchat.android.sync.GCSFilter.estimateMaxElementsForSize(gcsMaxBytes, p) }
                    GroupedSection(title = stringResource(R.string.debug_sync_settings)) {
                        DebugSliderRow(
                            label = stringResource(R.string.debug_max_packets_per_sync_fmt, seenCapacity),
                            valueText = "",
                            value = seenCapacity.toFloat(),
                            onValueChange = { manager.setSeenPacketCapacity(it.toInt()) },
                            valueRange = 10f..1000f,
                            steps = 99
                        )
                        DebugSliderRow(
                            label = stringResource(R.string.debug_max_gcs_filter_size_fmt, gcsMaxBytes),
                            valueText = "",
                            value = gcsMaxBytes.toFloat(),
                            onValueChange = { manager.setGcsMaxBytes(it.toInt()) },
                            valueRange = 128f..1024f,
                            steps = 0
                        )
                        DebugSliderRow(
                            label = stringResource(R.string.debug_target_fpr_fmt, gcsFpr),
                            valueText = "",
                            value = gcsFpr.toFloat(),
                            onValueChange = { manager.setGcsFprPercent(it.toDouble()) },
                            valueRange = 0.1f..5.0f,
                            steps = 49
                        )
                        GroupedDivider()
                        DebugCardNote(
                            stringResource(R.string.debug_derived_p_fmt, p.toString(), nmax.toString()),
                            mono = true
                        )
                    }
                }

                // Connected devices
                item {
                    val localAddr = remember { meshService.connectionManager.getLocalAdapterAddress() }
                    GroupedSection(title = stringResource(R.string.debug_connected_devices)) {
                        DebugCardNote(
                            stringResource(R.string.debug_our_device_id_fmt, localAddr ?: stringResource(R.string.unknown)),
                            mono = true
                        )
                        if (connectedDevices.isEmpty()) {
                            GroupedDivider()
                            DebugCardNote(stringResource(R.string.debug_none))
                        } else {
                            connectedDevices.forEach { dev ->
                                GroupedDivider()
                                val roleLabel = if (dev.connectionType == ConnectionType.GATT_SERVER) {
                                    stringResource(R.string.debug_role_server)
                                } else {
                                    stringResource(R.string.debug_role_client)
                                }
                                DebugDeviceRow(
                                    title = (dev.peerID ?: stringResource(R.string.unknown)) + " • ${dev.deviceAddress}",
                                    detail = "${dev.nickname ?: ""} • " +
                                        stringResource(R.string.debug_rssi_fmt, dev.rssi ?: stringResource(R.string.debug_question_mark)) +
                                        " • $roleLabel" +
                                        (if (dev.isDirectConnection) stringResource(R.string.debug_direct_suffix) else ""),
                                    actionText = stringResource(R.string.debug_disconnect),
                                    actionColor = colorScheme.error,
                                    onAction = { meshService.connectionManager.disconnectAddress(dev.deviceAddress) }
                                )
                            }
                        }
                    }
                }

                // Recent scan results
                item {
                    GroupedSection(title = stringResource(R.string.debug_recent_scan_results)) {
                        if (scanResults.isEmpty()) {
                            DebugCardNote(stringResource(R.string.debug_none))
                        } else {
                            scanResults.forEachIndexed { index, res ->
                                if (index > 0) GroupedDivider()
                                DebugDeviceRow(
                                    title = (res.peerID ?: stringResource(R.string.unknown)) + " • ${res.deviceAddress}",
                                    detail = stringResource(R.string.debug_rssi_fmt, res.rssi.toString()),
                                    actionText = stringResource(R.string.debug_connect),
                                    actionColor = colorScheme.primary,
                                    onAction = { meshService.connectionManager.connectToAddress(res.deviceAddress) }
                                )
                            }
                        }
                    }
                }

                // Debug console
                item {
                    GroupedSection(
                        title = stringResource(R.string.debug_debug_console),
                        titleTrailing = {
                            BitchatTextButton(
                                text = stringResource(R.string.debug_clear),
                                onClick = { manager.clearDebugMessages() },
                                color = colorScheme.error
                            )
                        }
                    ) {
                        if (debugMessages.isEmpty()) {
                            DebugCardNote(stringResource(R.string.debug_none))
                        } else {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                debugMessages.takeLast(100).reversed().forEach { msg ->
                                    Text("${msg.content}", style = debugMonoSmallStyle(), color = colorScheme.onSurface)
                                }
                            }
                        }
                    }
                }
            }

            BitchatSheetTopBar(
                onClose = onDismiss,
                modifier = Modifier.align(Alignment.TopCenter),
                backgroundAlpha = topBarAlpha,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        IconTile(
                            icon = Icons.Filled.BugReport,
                            color = bitchatPalette.accentOrange,
                            size = 28.dp
                        )
                        BitchatSheetTitle(
                            text = stringResource(R.string.debug_tools)
                        )
                    }
                }
            )
        }
    }
}

/** Direction label with its live counters in mono. */
@Composable
private fun RelayDirectionHeader(title: String, stats: String) {
    val colorScheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = colorScheme.onSurface)
        Text(stats, style = debugMonoSmallStyle(), color = colorScheme.onSurfaceVariant)
    }
}

/** Sub-list heading inside a card: label plus mono count. */
@Composable
private fun DebugListHeader(title: String, count: Int) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = colorScheme.onSurface, modifier = Modifier.weight(1f))
        Text(count.toString(), style = debugMonoStyle(), color = colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DrawGraphBlock(
    title: String,
    stackedKeys: List<String>,
    stackedSeries: Map<String, List<Float>>,
    overallSeries: List<Float>?,
    graphMode: GraphMode,
    highlightedKey: String?,
    onToggleHighlight: (String) -> Unit,
    ensureColors: (List<String>) -> Unit,
    colorForKey: (String) -> Color,
    legendTitleFor: (String) -> String,
    legendMetricsFor: (String) -> String
) {
    val colorScheme = MaterialTheme.colorScheme
    val axisColor = LocalBitchatPalette.current.cardDivider
    val overallColor = colorScheme.primary
    val axisLabelStyle = debugMonoSmallStyle()
    val leftGutter = 40.dp
    Box(Modifier.fillMaxWidth().height(56.dp)) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val axisPx = leftGutter.toPx()
            val barCount = 60
            val availW = (size.width - axisPx).coerceAtLeast(1f)
            val w = availW / barCount
            val h = size.height
            drawLine(
                color = axisColor,
                start = androidx.compose.ui.geometry.Offset(axisPx, h - 1f),
                end = androidx.compose.ui.geometry.Offset(size.width, h - 1f),
                strokeWidth = 1f
            )

            when (graphMode) {
                GraphMode.OVERALL -> {
                    val maxValRaw = (overallSeries?.maxOrNull() ?: 0f)
                    val maxVal = if (maxValRaw > 0f) maxValRaw else 0f
                    (overallSeries ?: emptyList()).forEachIndexed { i, value ->
                        if (value > 0f && maxVal > 0f) {
                            val ratio = (value / maxVal).coerceIn(0f, 1f)
                            val barHeight = (h * ratio).coerceAtLeast(0f)
                            if (barHeight > 0.5f) {
                                drawRect(
                                    color = overallColor,
                                    topLeft = androidx.compose.ui.geometry.Offset(x = axisPx + i * w, y = h - barHeight),
                                    size = androidx.compose.ui.geometry.Size(w, barHeight)
                                )
                            }
                        }
                    }
                }
                else -> {
                    val indices = 0 until 60
                    val totals = indices.map { idx ->
                        stackedSeries.values.sumOf { it.getOrNull(idx)?.toDouble() ?: 0.0 }.toFloat()
                    }
                    val maxTotal = (totals.maxOrNull() ?: 0f)
                    val drawKeysBars = if (stackedKeys.isNotEmpty()) stackedKeys else stackedSeries.keys.sorted()
                    indices.forEach { i ->
                        var yTop = h
                        if (maxTotal > 0f) {
                            ensureColors(drawKeysBars)
                            drawKeysBars.forEach { k ->
                                val v = stackedSeries[k]?.getOrNull(i) ?: 0f
                                if (v > 0f) {
                                    val ratio = (v / maxTotal).coerceIn(0f, 1f)
                                    val segH = (h * ratio)
                                    if (segH > 0.5f) {
                                        val top = (yTop - segH)
                                        val baseColor = colorForKey(k)
                                        val c = if (highlightedKey == null || highlightedKey == k) baseColor else baseColor.copy(alpha = 0.35f)
                                        drawRect(
                                            color = c,
                                            topLeft = androidx.compose.ui.geometry.Offset(x = axisPx + i * w, y = top),
                                            size = androidx.compose.ui.geometry.Size(w, segH)
                                        )
                                        yTop = top
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(leftGutter).fillMaxHeight()) {
                Text(
                    "p/s",
                    style = axisLabelStyle,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 2.dp).rotate(-90f)
                )
                val topLabel = when (graphMode) {
                    GraphMode.OVERALL -> (overallSeries?.maxOrNull() ?: 0f).toInt().toString()
                    else -> {
                        val totals = (0 until 60).map { idx -> stackedSeries.values.sumOf { it.getOrNull(idx)?.toDouble() ?: 0.0 }.toFloat() }
                        (totals.maxOrNull() ?: 0f).toInt().toString()
                    }
                }
                Text(
                    topLabel,
                    style = axisLabelStyle,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp)
                )
                Text(
                    "0",
                    style = axisLabelStyle,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 4.dp)
                )
            }
            Spacer(Modifier.weight(1f))
        }
    }

    val drawKeys = if (stackedKeys.isNotEmpty()) stackedKeys else stackedSeries.keys.sorted()
    if (graphMode != GraphMode.OVERALL && drawKeys.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            drawKeys.forEach { key ->
                val baseColor = colorForKey(key)
                val dimmed = highlightedKey != null && highlightedKey != key
                val swatchColor = if (dimmed) baseColor.copy(alpha = 0.35f) else baseColor
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onToggleHighlight(key) }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Box(Modifier.size(10.dp).background(swatchColor, RoundedCornerShape(3.dp)))
                    Column {
                        Text(
                            legendTitleFor(key),
                            style = axisLabelStyle,
                            color = colorScheme.onSurface.copy(alpha = if (dimmed) 0.6f else 1f)
                        )
                        Text(
                            legendMetricsFor(key),
                            style = axisLabelStyle,
                            color = colorScheme.onSurfaceVariant.copy(alpha = if (dimmed) 0.6f else 1f)
                        )
                    }
                }
            }
        }
    }
}
