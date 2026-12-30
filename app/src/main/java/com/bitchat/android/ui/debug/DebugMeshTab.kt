package com.bitchat.android.ui.debug

import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.component.paper.ArrangedItems
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealEach
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.diagnostics.ConnectedDevice
import com.bitchat.android.diagnostics.ConnectionType
import com.bitchat.android.diagnostics.DebugScanResult
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.services.meshgraph.MeshGraphService
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.wifiaware.WifiAwareController

/** What the mesh looks like right now: who is there, who we hold a link to, and what flows. */
internal fun LazyListScope.debugMeshTab(
    manager: DebugSettingsManager,
    meshService: BluetoothMeshService,
    graphState: MeshGraphState,
    traffic: TrafficHistory,
    connectedDevices: List<ConnectedDevice>,
    scanResults: List<DebugScanResult>,
    knownPeerByAddress: Map<String, String>,
    knownNicknames: Map<String, String>,
    text: DebugMeshText,
    arranged: ArrangedItems<*>
) {
    item(key = "topology") {
        Column(itemMotion(arranged)) {
            DebugSectionHeader(stringResource(R.string.debug_topology))
            TopologyCard(graphState, meshService.myPeerID, connectedDevices)
        }
    }

    item(key = "devices_header") {
        Box(itemMotion(arranged)) {
            DebugSectionHeader(stringResource(R.string.debug_connected_devices))
        }
    }
    debugCardItems(
        keyPrefix = "device",
        items = connectedDevices,
        key = ConnectedDevice::listKey,
        emptyText = text.noDevices,
        arranged = arranged
    ) { index, device ->
        PaperReveal(index > 0) { DeviceDivider() }
        ConnectedDeviceRow(device) { meshService.connectionManager.disconnectAddress(device.deviceAddress) }
    }

    item(key = "traffic") {
        Column(itemMotion(arranged)) {
            DebugSectionHeader(stringResource(R.string.debug_traffic))
            TrafficCard(manager, traffic, connectedDevices, knownPeerByAddress, knownNicknames)
        }
    }

    item(key = "scan_header") {
        Box(itemMotion(arranged)) {
            DebugSectionHeader(stringResource(R.string.debug_recent_scan_results))
        }
    }
    debugCardItems(
        keyPrefix = "scan",
        items = scanResults,
        key = { it.deviceAddress },
        emptyText = text.noScanResults,
        arranged = arranged
    ) { index, result ->
        PaperReveal(index > 0) { DeviceDivider() }
        ScanResultRow(result) { meshService.connectionManager.connectToAddress(result.deviceAddress) }
    }
}

/** A peer can hold both server and client links at the same BLE address. */
internal val ConnectedDevice.listKey: String get() = "$deviceAddress:$connectionType"

/** Strings needed while building the list, where resources cannot be read. */
internal class DebugMeshText(val noDevices: String, val noScanResults: String)

/**
 * Advertisements arrive constantly and each one moves its device to the end of the manager's
 * list. A fixed order keeps the row under the finger where it is: known peers first, then by
 * address.
 */
internal fun List<DebugScanResult>.inStableOrder(): List<DebugScanResult> =
    asReversed()
        .distinctBy { it.deviceAddress }
        .sortedWith(compareBy({ it.peerID == null }, { it.deviceAddress }))

@Composable
private fun DeviceDivider() {
    PaperDivider(startInset = DebugDeviceDividerInset)
}

@Composable
private fun TopologyCard(
    graphState: MeshGraphState,
    localPeerID: String,
    connectedDevices: List<ConnectedDevice>
) {
    val snapshot by remember { MeshGraphService.getInstance() }.graphState.collectAsStateWithLifecycle()
    val wifiAwareConnected by WifiAwareController.connectedPeers.collectAsStateWithLifecycle()
    val wifiAwarePeerIDs = remember(wifiAwareConnected) { wifiAwareConnected.keys.toSet() }
    // Signal strength changes every second; only the set of linked peers matters here.
    val blePeerIDs = connectedDevices.mapNotNull { it.peerID }.toSet()
    LaunchedEffect(graphState, snapshot, blePeerIDs, wifiAwarePeerIDs, localPeerID) {
        graphState.setTopology(snapshot.nodes, snapshot.edges) { edge ->
            buildSet {
                if (isDirectLink(edge, blePeerIDs, localPeerID)) add(MeshTransport.BLUETOOTH)
                if (isDirectLink(edge, wifiAwarePeerIDs, localPeerID)) add(MeshTransport.WIFI_AWARE)
            }
        }
    }

    DebugCard {
        PaperSwap(snapshot, contentKey = { it.nodes.isEmpty() }) { shown ->
            if (shown.nodes.isEmpty()) EmptyTopology() else Topology(graphState, shown, localPeerID)
        }
    }
}

@Composable
private fun EmptyTopology() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp),
        contentAlignment = Alignment.Center
    ) {
        DebugCaption(
            text = stringResource(R.string.debug_topology_empty),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(24.dp)
        )
    }
}

@Composable
private fun Topology(
    graphState: MeshGraphState,
    snapshot: MeshGraphService.GraphSnapshot,
    localPeerID: String
) {
    val summary = stringResource(R.string.debug_topology_summary, snapshot.nodes.size, snapshot.edges.size)
    val colorOf = meshNodeColor(localPeerID)
    Column {
        MeshGraph(
            state = graphState,
            localPeerID = localPeerID,
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .semantics { contentDescription = summary }
        )
        PaperDivider()
        DebugCaption(
            text = summary,
            color = LocalPaperPalette.current.ink,
            modifier = Modifier.padding(start = PaperSpacing.Card, end = PaperSpacing.Card, top = 12.dp)
        )
        // The gaps between the chips are theirs, so that they come and go with them.
        Box(Modifier.padding(start = PaperSpacing.Card, top = 8.dp, bottom = 8.dp)) {
            PaperRevealEach(
                items = snapshot.nodes,
                itemKey = { it.peerID },
                style = PaperRevealStyle.Inline,
                container = { chips -> FlowRow(Modifier.fillMaxWidth()) { chips() } }
            ) { node ->
                Row(
                    modifier = Modifier.padding(end = 16.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PaperDot(color = colorOf(node.peerID))
                    PaperReveal(
                        value = node.nickname?.takeIf { it.isNotBlank() },
                        style = PaperRevealStyle.Inline
                    ) {
                        DebugCaption(it, Modifier.padding(start = 6.dp), LocalPaperPalette.current.ink)
                    }
                    DebugMono(
                        text = node.peerID.take(8),
                        modifier = Modifier.padding(start = 6.dp),
                        color = LocalPaperPalette.current.inkFaint
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectedDeviceRow(device: ConnectedDevice, onDisconnect: () -> Unit) {
    val role = stringResource(
        if (device.connectionType == ConnectionType.GATT_SERVER) R.string.debug_role_server
        else R.string.debug_role_client
    )
    // Resource whitespace is trimmed, so the suffix arrives without its leading space.
    val direct = if (device.isDirectConnection) " " + stringResource(R.string.debug_direct_suffix).trim() else ""
    DebugDeviceRow(
        dotColor = deviceColor(device.peerID),
        title = device.nickname?.takeIf { it.isNotBlank() }
            ?: device.peerID
            ?: stringResource(R.string.unknown),
        subtitle = listOfNotNull(
            device.peerID.takeIf { !device.nickname.isNullOrBlank() },
            addressAndSignal(device.deviceAddress, device.rssi),
            "$role$direct"
        ).joinToString("\n"),
        actionLabel = stringResource(R.string.debug_disconnect),
        actionColor = LocalPaperPalette.current.accentRed,
        onAction = onDisconnect
    )
}

@Composable
private fun ScanResultRow(result: DebugScanResult, onConnect: () -> Unit) {
    DebugDeviceRow(
        dotColor = deviceColor(result.peerID),
        title = result.peerID ?: result.deviceName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.unknown),
        subtitle = addressAndSignal(result.deviceAddress, result.rssi) + when {
            result.isLegacy == true -> " / legacy 1M"
            result.primaryPhy != null -> " / extended " + com.bitchat.android.mesh.BleLongRangePolicy.phyName(result.primaryPhy!!)
            else -> ""
        },
        actionLabel = stringResource(R.string.debug_connect),
        onAction = onConnect
    )
}

private fun addressAndSignal(address: String, rssi: Int?): String =
    if (rssi == null) address else "$address • $rssi dBm"

@Composable
private fun deviceColor(peerID: String?) =
    if (peerID == null) LocalPaperPalette.current.inkFaint else meshNodeColor(null)(peerID)

@Composable
private fun TrafficCard(
    manager: DebugSettingsManager,
    traffic: TrafficHistory,
    connectedDevices: List<ConnectedDevice>,
    knownPeerByAddress: Map<String, String>,
    knownNicknames: Map<String, String>
) {
    val relayEnabled by manager.packetRelayEnabled.collectAsStateWithLifecycle()
    val graph by remember { MeshGraphService.getInstance() }.graphState.collectAsStateWithLifecycle()
    var grouping by rememberSaveable { mutableStateOf(TrafficGrouping.OVERALL) }
    var highlightedKey by rememberSaveable { mutableStateOf<String?>(null) }

    val nicknames = remember(graph, connectedDevices, knownNicknames) {
        buildMap {
            graph.nodes.forEach { node ->
                node.nickname?.takeIf { it.isNotBlank() }?.let { put(node.peerID, it) }
            }
            putAll(knownNicknames)
            connectedDevices.forEach { device ->
                val peerID = device.peerID ?: return@forEach
                device.nickname?.takeIf { it.isNotBlank() }?.let { put(peerID, it) }
            }
        }
    }
    val peerByAddress = remember(connectedDevices, knownPeerByAddress) {
        buildMap {
            putAll(knownPeerByAddress)
            connectedDevices.forEach { device ->
                device.peerID?.let { put(device.deviceAddress, it) }
            }
        }
    }

    fun peerName(peerID: String): String = nicknames[peerID]?.takeIf { it.isNotBlank() } ?: peerID.take(8)
    fun nameFor(key: String): String = when (grouping) {
        TrafficGrouping.DEVICE -> peerByAddress[key]?.let { "${peerName(it)} $key" } ?: key
        else -> peerName(key)
    }

    val colorOf = meshNodeColor(null)
    DebugCard {
        PaperToggleRow(
            icon = PaperIcons.Mesh,
            title = stringResource(R.string.debug_packet_relay),
            subtitle = stringResource(R.string.debug_packet_relay_hint),
            checked = relayEnabled,
            onCheckedChange = manager::setPacketRelayEnabled
        )
        PaperDivider()
        Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
            PaperSegmented(
                options = TrafficGrouping.entries,
                selected = grouping,
                label = {
                    when (it) {
                        TrafficGrouping.OVERALL -> stringResource(R.string.debug_traffic_overall)
                        TrafficGrouping.DEVICE -> stringResource(R.string.debug_traffic_by_device)
                        TrafficGrouping.PEER -> stringResource(R.string.debug_traffic_by_peer)
                    }
                },
                onSelect = {
                    grouping = it
                    highlightedKey = null
                }
            )
        }
        listOf(
            R.string.debug_traffic_incoming to traffic.incoming,
            R.string.debug_traffic_outgoing to traffic.outgoing
        ).forEach { (titleRes, data) ->
            TrafficChart(
                title = stringResource(titleRes),
                overall = data[TrafficGrouping.OVERALL] ?: TrafficData(),
                split = if (grouping == TrafficGrouping.OVERALL) null else data[grouping] ?: TrafficData(),
                colorFor = { key -> colorOf(peerByAddress[key] ?: key) },
                nameFor = ::nameFor,
                highlightedKey = highlightedKey,
                onToggleHighlight = { key -> highlightedKey = key.takeIf { it != highlightedKey } }
            )
        }
    }
}
