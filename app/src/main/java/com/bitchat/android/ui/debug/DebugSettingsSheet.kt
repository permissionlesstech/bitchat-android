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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperBadge
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperChip
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.onboarding.PermissionManager
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.paperSliderColors
import com.bitchat.android.ui.rememberPressScale
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.util.DistributionInfoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.diagnostics.DebugMessage
import com.bitchat.android.diagnostics.ConnectionType

// MARK: - Soft Paper building blocks for the developer sheet

/**
 * One developer section: a white card with a glyph tile and a sans title, an optional trailing
 * control (usually the section's master switch), then dense content.
 */
@Composable
internal fun DebugCard(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPaperPalette.current
    PaperCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(PaperSpacing.Card)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PaperRowIcon(icon = icon)
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.ink,
                modifier = Modifier.weight(1f)
            )
            trailing?.invoke()
        }
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

/** A full-width switch line inside a [DebugCard]; the whole line is the toggle. */
@Composable
internal fun DebugToggleLine(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    meta: String? = null,
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = palette.inkMuted, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) palette.ink else palette.inkFaint
            )
            if (subtitle != null) DebugHint(subtitle)
        }
        if (meta != null) MonoLabel(text = meta)
        PaperSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Muted explanatory copy. */
@Composable
internal fun DebugHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = LocalPaperPalette.current.inkMuted,
        modifier = modifier
    )
}

/** A machine value: counts, IDs, addresses. */
@Composable
internal fun DebugValue(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalPaperPalette.current.ink,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text = text,
        style = PaperType.monoValue,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

/** Label on the left, mono value on the right, ink slider underneath. */
@Composable
internal fun DebugSliderLine(
    label: String,
    valueText: String?,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
) {
    val palette = LocalPaperPalette.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                modifier = Modifier.weight(1f)
            )
            if (valueText != null) DebugValue(valueText)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            colors = paperSliderColors()
        )
    }
}

/** Small pill action in a list row: `Connect`, `Disconnect`, `Clear`. */
@Composable
internal fun DebugPillAction(
    text: String,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    val palette = LocalPaperPalette.current
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.95f)
    val color = if (destructive) palette.accentRed else palette.ink
    Box(
        modifier = Modifier
            .scale(scale)
            .heightIn(min = 32.dp)
            .clip(PaperShapes.Pill)
            .background(
                if (destructive) palette.accentRed.copy(alpha = if (palette.isDark) 0.16f else 0.10f) else palette.sunken,
                PaperShapes.Pill
            )
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }
}

/** A sunken well holding one record (a device, a scan result). */
@Composable
private fun DebugWellRow(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(LocalPaperPalette.current.sunken, PaperShapes.Well)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

// MARK: - Sections

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MeshTopologySection(
    localPeerID: String? = null,
    blePeerIDs: Set<String> = emptySet(),
) {
    val palette = LocalPaperPalette.current
    val graphService = remember { MeshGraphService.getInstance() }
    val snapshot by graphService.graphState.collectAsState()
    val wifiAwareConnected by com.bitchat.android.wifiaware.WifiAwareController.connectedPeers.collectAsState()
    val wifiAwarePeerIDs = remember(wifiAwareConnected) { wifiAwareConnected.keys.toSet() }

    val nodes = snapshot.nodes
    val edges = snapshot.edges

    DebugCard(
        title = "Mesh topology",
        icon = Icons.Filled.Hub,
        trailing = if (nodes.isNotEmpty()) {
            { PaperBadge(text = "${nodes.size} · ${edges.size}") }
        } else null
    ) {
        if (nodes.isEmpty()) {
            PaperEmptyState(
                icon = Icons.Filled.Hub,
                title = "No gossip yet",
                modifier = Modifier
                    .background(palette.sunken.copy(alpha = 0.5f), PaperShapes.CardSmall)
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
                    .height(300.dp)
                    .clip(PaperShapes.CardSmall)
                    .background(palette.paper)
            )

            // Flexible peer list: identity dot, nickname, short ID.
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                nodes.forEach { node ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PaperDot(
                            color = if (node.peerID == localPeerID) {
                                palette.ink
                            } else {
                                colorForPeer(PeerIdentity.mesh(node.peerID), palette)
                            }
                        )
                        Text(
                            text = node.nickname ?: "Unknown",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.ink,
                            maxLines = 1
                        )
                        DebugValue(text = node.peerID.take(8), color = palette.inkFaint, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun DistributionInfoSection(info: DistributionInfoProvider.DistributionInfo?) {
    val context = LocalContext.current
    val palette = LocalPaperPalette.current

    DebugCard(title = "Distribution info", icon = Icons.Filled.Devices) {
        if (info == null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = palette.ink,
                    trackColor = palette.sunken
                )
                DebugHint("Inspecting installed package…")
            }
        } else {
            DistributionInfoRow("Install source", info.installSource)
            info.installerPackage?.let {
                DistributionInfoRow("Installer package", it)
            }
            DistributionInfoRow("Package format", info.packageFormat)
            DistributionInfoRow("APK architecture", info.architecture)
            DistributionInfoRow("Sharing source", info.sharingSource)
            DistributionInfoRow("Version", "${info.versionName} (${info.versionCode})")
            DistributionInfoRow("Signing channel", info.signingChannel)
            DistributionInfoRow(
                label = "Certificate SHA-256",
                value = info.certificateSha256 ?: "Unavailable"
            )

            if (info.certificateSha256 != null) {
                PaperButton(
                    text = "Copy certificate fingerprint",
                    onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText(
                                "BitChat signing certificate SHA-256",
                                info.certificateSha256
                            )
                        )
                        Toast.makeText(context, "Certificate fingerprint copied", Toast.LENGTH_SHORT).show()
                    },
                    style = PaperButtonStyle.Tonal,
                    leadingIcon = Icons.Filled.ContentCopy,
                    compact = true
                )
            }
        }
    }
}

@Composable
private fun DistributionInfoRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        MonoLabel(text = label)
        DebugValue(text = value)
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
    val palette = LocalPaperPalette.current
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
                    com.bitchat.android.diagnostics.ConnectedDevice(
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

    BitchatScreenContainer {
        // Mark debug sheet visible/invisible to gate heavy work
        LaunchedEffect(Unit) { DebugSettingsManager.getInstance().setDebugSheetVisible(true) }
        DisposableEffect(Unit) {
            onDispose { DebugSettingsManager.getInstance().setDebugSheetVisible(false) }
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PaperSpacing.Screen),
                contentPadding = PaddingValues(top = 72.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Text(
                        text = stringResource(R.string.debug_tools_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted,
                        modifier = Modifier.padding(horizontal = 6.dp)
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
                    DebugCard(
                        title = stringResource(R.string.debug_verbose_logging),
                        icon = Icons.Filled.Terminal,
                        trailing = {
                            PaperSwitch(checked = verboseLogging, onCheckedChange = { manager.setVerboseLoggingEnabled(it) })
                        }
                    ) {
                        DebugHint(stringResource(R.string.debug_verbose_hint))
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
                    DebugCard(title = stringResource(R.string.debug_bluetooth_roles), icon = Icons.Filled.Bluetooth) {
                        DebugToggleLine(
                            label = stringResource(R.string.debug_gatt_server),
                            checked = gattServerEnabled,
                            onCheckedChange = {
                                manager.setGattServerEnabled(it)
                                scope.launch {
                                    if (it) meshService.connectionManager.startServer() else meshService.connectionManager.stopServer()
                                }
                            }
                        )
                        val serverCount = connectedDevices.count { it.connectionType == ConnectionType.GATT_SERVER }
                        DebugValue(stringResource(R.string.debug_connections_fmt, serverCount, maxServer), color = palette.inkMuted)
                        DebugSliderLine(
                            label = stringResource(R.string.debug_max_server),
                            valueText = maxServer.toString(),
                            value = maxServer.toFloat(),
                            onValueChange = { manager.setMaxServerConnections(it.toInt().coerceAtLeast(1)) },
                            valueRange = 1f..32f,
                            steps = 30
                        )
                        PaperDivider()
                        DebugToggleLine(
                            label = stringResource(R.string.debug_gatt_client),
                            checked = gattClientEnabled,
                            onCheckedChange = {
                                manager.setGattClientEnabled(it)
                                scope.launch {
                                    if (it) meshService.connectionManager.startClient() else meshService.connectionManager.stopClient()
                                }
                            }
                        )
                        val clientCount = connectedDevices.count { it.connectionType == ConnectionType.GATT_CLIENT }
                        DebugValue(stringResource(R.string.debug_connections_fmt, clientCount, maxClient), color = palette.inkMuted)
                        DebugSliderLine(
                            label = stringResource(R.string.debug_max_client),
                            valueText = maxClient.toString(),
                            value = maxClient.toFloat(),
                            onValueChange = { manager.setMaxClientConnections(it.toInt().coerceAtLeast(1)) },
                            valueRange = 1f..32f,
                            steps = 30
                        )
                        PaperDivider()
                        val overallCount = connectedDevices.size
                        DebugValue(stringResource(R.string.debug_overall_connections_fmt, overallCount, maxOverall), color = palette.inkMuted)
                        DebugSliderLine(
                            label = stringResource(R.string.debug_max_overall),
                            valueText = maxOverall.toString(),
                            value = maxOverall.toFloat(),
                            onValueChange = { manager.setMaxConnectionsOverall(it.toInt().coerceAtLeast(1)) },
                            valueRange = 1f..32f,
                            steps = 30
                        )
                        DebugHint(stringResource(R.string.debug_roles_hint))
                    }
                }

                // Transport toggles (BLE + Wi‑Fi Aware)
                item {
                    DebugCard(title = "Transports", icon = Icons.Filled.Devices) {
                        DebugToggleLine(
                            label = "BLE",
                            checked = bleEnabled,
                            onCheckedChange = { manager.setBleEnabled(it) },
                            leadingIcon = Icons.Filled.Bluetooth
                        )
                        DebugToggleLine(
                            label = "Wi‑Fi Aware",
                            checked = wifiAwareEnabled && wifiAwareSupported,
                            enabled = wifiAwareSupported,
                            onCheckedChange = { on ->
                                if (on) enableWifiAware() else manager.setWifiAwareEnabled(false)
                            },
                            leadingIcon = Icons.Filled.Wifi,
                            meta = when {
                                !wifiAwareSupported -> "unsupported"
                                wifiAwareAvailable -> "available"
                                else -> "unavailable"
                            }
                        )
                        DebugToggleLine(
                            label = "Wi‑Fi Aware verbose logging",
                            checked = wifiAwareVerbose,
                            onCheckedChange = { manager.setWifiAwareVerbose(it) },
                            modifier = Modifier.padding(start = 28.dp)
                        )
                    }
                }

                // Packet relay controls and stats
                item {
                    DebugCard(
                        title = stringResource(R.string.debug_packet_relay),
                        icon = Icons.Filled.PowerSettingsNew,
                        trailing = {
                            PaperSwitch(checked = packetRelayed, onCheckedChange = { manager.setPacketRelayEnabled(it) })
                        }
                    ) {
                        // Persistent notification is controlled by About sheet (MeshServicePreferences.isBackgroundEnabled)
                        // Toggle: overall vs per-connection vs per-peer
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

                        // Mode selector
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PaperChip(
                                text = "Overall",
                                selected = graphMode == GraphMode.OVERALL,
                                onClick = { graphMode = GraphMode.OVERALL }
                            )
                            PaperChip(
                                text = "Per Device",
                                selected = graphMode == GraphMode.PER_DEVICE,
                                onClick = { graphMode = GraphMode.PER_DEVICE },
                                leadingIcon = Icons.Filled.Devices
                            )
                            PaperChip(
                                text = "Per Peer",
                                selected = graphMode == GraphMode.PER_PEER,
                                onClick = { graphMode = GraphMode.PER_PEER },
                                leadingIcon = Icons.Filled.SettingsEthernet
                            )
                        }

                        // Time series state
                        var overallSeriesIncoming by rememberSaveable { mutableStateOf(List(60) { 0f }) }
                        var overallSeriesOutgoing by rememberSaveable { mutableStateOf(List(60) { 0f }) }
                        var stackedKeysIncoming by rememberSaveable { mutableStateOf(listOf<String>()) }
                        var stackedKeysOutgoing by rememberSaveable { mutableStateOf(listOf<String>()) }
                        var stackedSeriesIncoming by rememberSaveable { mutableStateOf<Map<String, List<Float>>>(emptyMap()) }
                        var stackedSeriesOutgoing by rememberSaveable { mutableStateOf<Map<String, List<Float>>>(emptyMap()) }
                        var highlightedKey by rememberSaveable { mutableStateOf<String?>(null) }

                        // Series are coloured by identity: a peer keeps the hue it has everywhere
                        // else in the app, and a device takes its peer's hue once it is known.
                        fun colorForKey(key: String): Color {
                            val peerID = when (graphMode) {
                                GraphMode.PER_DEVICE ->
                                    connectedDevices.firstOrNull { it.deviceAddress == key }?.peerID
                                        ?: devicePeerMap.value[key]
                                else -> null
                            } ?: key
                            return colorForPeer(PeerIdentity.mesh(peerID), palette)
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

                        // Render two blocks: Incoming and Outgoing
                        GraphHeading(
                            title = "Incoming",
                            stats = "${relayStats.lastSecondIncoming}/s • ${relayStats.lastMinuteIncoming}/m • ${relayStats.last15MinuteIncoming}/15m • total ${relayStats.totalIncomingCount}"
                        )
                        DrawGraphBlock(
                            stackedKeys = stackedKeysIncoming,
                            stackedSeries = stackedSeriesIncoming,
                            overallSeries = if (graphMode == GraphMode.OVERALL) overallSeriesIncoming else null,
                            graphMode = graphMode,
                            highlightedKey = highlightedKey,
                            onToggleHighlight = { key -> highlightedKey = if (highlightedKey == key) null else key },
                            colorForKey = ::colorForKey,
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

                        Spacer(Modifier.height(4.dp))
                        GraphHeading(
                            title = "Outgoing",
                            stats = "${relayStats.lastSecondOutgoing}/s • ${relayStats.lastMinuteOutgoing}/m • ${relayStats.last15MinuteOutgoing}/15m • total ${relayStats.totalOutgoingCount}"
                        )
                        DrawGraphBlock(
                            stackedKeys = stackedKeysOutgoing,
                            stackedSeries = stackedSeriesOutgoing,
                            overallSeries = if (graphMode == GraphMode.OVERALL) overallSeriesOutgoing else null,
                            graphMode = graphMode,
                            highlightedKey = highlightedKey,
                            onToggleHighlight = { key -> highlightedKey = if (highlightedKey == key) null else key },
                            colorForKey = ::colorForKey,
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

                // Wi‑Fi Aware controls and status
                item {
                    val running by com.bitchat.android.wifiaware.WifiAwareController.running.collectAsState()
                    val wifiStatusText = when {
                        !wifiAwareSupported -> "unsupported"
                        running -> "running"
                        !wifiAwareAvailable -> "unavailable"
                        else -> "stopped"
                    }
                    DebugCard(
                        title = "Wi‑Fi Aware",
                        icon = Icons.Filled.WifiTethering,
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                PaperDot(color = if (running) palette.accentGreen else palette.inkFaint)
                                MonoLabel(text = wifiStatusText, color = palette.inkMuted)
                            }
                        }
                    ) {
                        if (!wifiAwareSupported) {
                            DebugHint(wifiAwareSupportStatus?.reason ?: "Wi-Fi Aware is not supported on this device")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PaperButton(
                                text = "Start",
                                onClick = enableWifiAware,
                                enabled = wifiAwareSupported,
                                style = PaperButtonStyle.Tonal,
                                compact = true
                            )
                            PaperButton(
                                text = "Stop",
                                onClick = { manager.setWifiAwareEnabled(false) },
                                style = PaperButtonStyle.Tonal,
                                compact = true
                            )
                            PaperButton(
                                text = "Announce",
                                onClick = { com.bitchat.android.wifiaware.WifiAwareController.getService()?.sendBroadcastAnnounce() },
                                enabled = running,
                                style = PaperButtonStyle.Tonal,
                                compact = true
                            )
                        }
                        MonoLabel(text = "Discovered: ${wifiAwareDiscovered.size}", style = PaperType.monoSection)
                        if (wifiAwareDiscovered.isEmpty()) {
                            DebugHint("No discoveries yet")
                        } else {
                            wifiAwareDiscovered.entries.take(50).forEach { (peer, nick) ->
                                DebugValue("• ${if (nick.isBlank()) peer.take(8) + "…" else nick} (${peer.take(8)}…) ")
                            }
                        }
                        PaperDivider()
                        MonoLabel(text = "Connected: ${wifiAwareConnected.size}", style = PaperType.monoSection)
                        if (wifiAwareConnected.isEmpty()) {
                            DebugHint("No active sockets")
                        } else {
                            wifiAwareConnected.entries.take(50).forEach { (peer, ip) ->
                                DebugValue("• ${peer.take(8)}… @ $ip")
                            }
                        }
                    }
                }

                // Sync settings
                item {
                    DebugCard(title = stringResource(R.string.debug_sync_settings), icon = Icons.Filled.Sync) {
                        DebugSliderLine(
                            label = stringResource(R.string.debug_max_packets_per_sync_fmt, seenCapacity),
                            valueText = null,
                            value = seenCapacity.toFloat(),
                            onValueChange = { manager.setSeenPacketCapacity(it.toInt()) },
                            valueRange = 10f..1000f,
                            steps = 99
                        )
                        DebugSliderLine(
                            label = stringResource(R.string.debug_max_gcs_filter_size_fmt, gcsMaxBytes),
                            valueText = null,
                            value = gcsMaxBytes.toFloat(),
                            onValueChange = { manager.setGcsMaxBytes(it.toInt()) },
                            valueRange = 128f..1024f,
                            steps = 0
                        )
                        DebugSliderLine(
                            label = stringResource(R.string.debug_target_fpr_fmt, gcsFpr),
                            valueText = null,
                            value = gcsFpr.toFloat(),
                            onValueChange = { manager.setGcsFprPercent(it.toDouble()) },
                            valueRange = 0.1f..5.0f,
                            steps = 49
                        )
                        val p = remember(gcsFpr) { com.bitchat.android.sync.GCSFilter.deriveP(gcsFpr / 100.0) }
                        val nmax = remember(gcsFpr, gcsMaxBytes) { com.bitchat.android.sync.GCSFilter.estimateMaxElementsForSize(gcsMaxBytes, p) }
                        DebugValue(stringResource(R.string.debug_derived_p_fmt, p.toString(), nmax.toString()), color = palette.inkMuted)
                    }
                }

                // Connected devices
                item {
                    DebugCard(
                        title = stringResource(R.string.debug_connected_devices),
                        icon = Icons.Filled.Devices,
                        trailing = { PaperBadge(text = connectedDevices.size.toString()) }
                    ) {
                        val localAddr = remember { meshService.connectionManager.getLocalAdapterAddress() }
                        DebugValue(stringResource(R.string.debug_our_device_id_fmt, localAddr ?: stringResource(R.string.unknown)), color = palette.inkMuted)
                        if (connectedDevices.isEmpty()) {
                            DebugHint(stringResource(R.string.debug_none))
                        } else {
                            connectedDevices.forEach { dev ->
                                DebugWellRow {
                                    dev.peerID?.let { pid ->
                                        PaperDot(color = colorForPeer(PeerIdentity.mesh(pid), palette))
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        DebugValue((dev.peerID ?: stringResource(R.string.unknown)) + " • ${dev.deviceAddress}")
                                        val roleLabel = if (dev.connectionType == ConnectionType.GATT_SERVER) stringResource(R.string.debug_role_server) else stringResource(R.string.debug_role_client)
                                        DebugValue(
                                            "${dev.nickname ?: ""} • " + stringResource(R.string.debug_rssi_fmt, dev.rssi ?: stringResource(R.string.debug_question_mark)) + " • $roleLabel" + (if (dev.isDirectConnection) stringResource(R.string.debug_direct_suffix) else ""),
                                            color = palette.inkMuted
                                        )
                                    }
                                    DebugPillAction(
                                        text = stringResource(R.string.debug_disconnect),
                                        onClick = { meshService.connectionManager.disconnectAddress(dev.deviceAddress) },
                                        destructive = true
                                    )
                                }
                            }
                        }
                    }
                }

                // Recent scan results
                item {
                    DebugCard(
                        title = stringResource(R.string.debug_recent_scan_results),
                        icon = Icons.Filled.Bluetooth,
                        trailing = { PaperBadge(text = scanResults.size.toString()) }
                    ) {
                        if (scanResults.isEmpty()) {
                            DebugHint(stringResource(R.string.debug_none))
                        } else {
                            scanResults.forEach { res ->
                                DebugWellRow {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        DebugValue((res.peerID ?: stringResource(R.string.unknown)) + " • ${res.deviceAddress}")
                                        DebugValue(stringResource(R.string.debug_rssi_fmt, res.rssi.toString()), color = palette.inkMuted)
                                    }
                                    DebugPillAction(
                                        text = stringResource(R.string.debug_connect),
                                        onClick = { meshService.connectionManager.connectToAddress(res.deviceAddress) }
                                    )
                                }
                            }
                        }
                    }
                }

                // Debug console
                item {
                    DebugCard(
                        title = stringResource(R.string.debug_debug_console),
                        icon = Icons.Filled.BugReport,
                        trailing = {
                            DebugPillAction(
                                text = stringResource(R.string.debug_clear),
                                onClick = { manager.clearDebugMessages() },
                                destructive = true
                            )
                        }
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .background(palette.sunken, PaperShapes.Well)
                                .clip(PaperShapes.Well)
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (debugMessages.isEmpty()) {
                                DebugHint(stringResource(R.string.debug_none))
                            }
                            debugMessages.takeLast(100).reversed().forEach { msg ->
                                Text(
                                    "${msg.content}",
                                    style = PaperType.monoValue.copy(fontSize = 11.sp, lineHeight = 15.sp),
                                    color = palette.ink
                                )
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(16.dp)) }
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
                        Icon(
                            imageVector = Icons.Filled.BugReport,
                            contentDescription = null,
                            tint = palette.ink,
                            modifier = Modifier.size(20.dp)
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

/** `INCOMING` label with its live counters beside it. */
@Composable
private fun GraphHeading(title: String, stats: String) {
    val palette = LocalPaperPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        MonoLabel(text = title, style = PaperType.monoSection, color = palette.inkMuted)
        Text(stats, style = PaperType.monoLabel, color = palette.inkFaint)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DrawGraphBlock(
    stackedKeys: List<String>,
    stackedSeries: Map<String, List<Float>>,
    overallSeries: List<Float>?,
    graphMode: GraphMode,
    highlightedKey: String?,
    onToggleHighlight: (String) -> Unit,
    colorForKey: (String) -> Color,
    legendTitleFor: (String) -> String,
    legendMetricsFor: (String) -> String
) {
    val palette = LocalPaperPalette.current
    val leftGutter = 40.dp
    val axisColor = palette.hairline
    val overallColor = palette.ink
    Box(
        Modifier
            .fillMaxWidth()
            .height(64.dp)
            .background(palette.sunken.copy(alpha = 0.5f), PaperShapes.Well)
            .padding(vertical = 6.dp, horizontal = 4.dp)
    ) {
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
                strokeWidth = 1.dp.toPx()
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
                                    topLeft = androidx.compose.ui.geometry.Offset(x = axisPx + i * w + w * 0.1f, y = h - barHeight),
                                    size = androidx.compose.ui.geometry.Size(w * 0.8f, barHeight)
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
                            drawKeysBars.forEach { k ->
                                val v = stackedSeries[k]?.getOrNull(i) ?: 0f
                                if (v > 0f) {
                                    val ratio = (v / maxTotal).coerceIn(0f, 1f)
                                    val segH = (h * ratio)
                                    if (segH > 0.5f) {
                                        val top = (yTop - segH)
                                        val baseColor = colorForKey(k)
                                        val c = if (highlightedKey == null || highlightedKey == k) baseColor else baseColor.copy(alpha = 0.3f)
                                        drawRect(
                                            color = c,
                                            topLeft = androidx.compose.ui.geometry.Offset(x = axisPx + i * w + w * 0.1f, y = top),
                                            size = androidx.compose.ui.geometry.Size(w * 0.8f, segH)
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
                    style = PaperType.monoLabel,
                    color = palette.inkFaint,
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
                    style = PaperType.monoLabel,
                    color = palette.inkMuted,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp)
                )
                Text(
                    "0",
                    style = PaperType.monoLabel,
                    color = palette.inkFaint,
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
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            drawKeys.forEach { key ->
                val baseColor = colorForKey(key)
                val dimmed = highlightedKey != null && highlightedKey != key
                val swatchColor = if (dimmed) baseColor.copy(alpha = 0.3f) else baseColor
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { onToggleHighlight(key) }
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Box(Modifier.size(10.dp).background(swatchColor, CircleShape))
                    Column {
                        Text(
                            legendTitleFor(key),
                            style = PaperType.monoLabel,
                            color = if (dimmed) palette.inkFaint else palette.ink
                        )
                        Text(
                            legendMetricsFor(key),
                            style = PaperType.monoLabel.copy(fontSize = 9.sp),
                            color = if (dimmed) palette.inkFaint.copy(alpha = 0.7f) else palette.inkMuted
                        )
                    }
                }
            }
        }
    }
}
