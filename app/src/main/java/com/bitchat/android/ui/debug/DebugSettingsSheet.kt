package com.bitchat.android.ui.debug

import com.bitchat.android.core.ui.component.paper.rememberArrangedItems
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.diagnostics.ConnectedDevice
import com.bitchat.android.diagnostics.ConnectionType
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.util.DistributionInfoProvider
import com.bitchat.android.wifiaware.WifiAwareController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class DebugTab(val titleRes: Int) {
    MESH(R.string.debug_tab_mesh),
    RADIO(R.string.debug_tab_radio),
    LOGS(R.string.debug_tab_logs),
    APP(R.string.debug_tab_app)
}

/**
 * Developer screen, reached from the bottom of the Settings tab.
 *
 * Split into tabs by question: what is the mesh doing, how is the radio set up, what was logged,
 * and what is this build. Each tab observes only what it shows, so a busy mesh does not redraw
 * the whole screen.
 */
@Composable
fun DebugSettingsSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    meshService: BluetoothMeshService
) {
    if (!isPresented) return

    val manager = remember { DebugSettingsManager.getInstance() }
    val lifecycleOwner = LocalLifecycleOwner.current
    // Kept here rather than in the tab: they outlive switching to another tab and back.
    val graphState = remember { MeshGraphState() }
    val traffic = remember { TrafficHistory() }
    var knownPeerByAddress by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var knownNicknames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(manager, meshService, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            manager.setDebugSheetVisible(true)
            try {
                while (true) {
                    val snapshot = pollDebugState(manager, meshService)
                    if (snapshot.peerByAddress.any { (k, v) -> knownPeerByAddress[k] != v }) {
                        knownPeerByAddress = knownPeerByAddress + snapshot.peerByAddress
                    }
                    if (snapshot.nicknames.any { (k, v) -> knownNicknames[k] != v }) {
                        knownNicknames = knownNicknames + snapshot.nicknames
                    }
                    traffic.sample(manager, refresh = false)
                    delay(1_000L)
                }
            } finally {
                manager.setDebugSheetVisible(false)
                // Packets arriving while backgrounded have no per-second timing; avoid a resume spike.
                traffic.reset()
            }
        }
    }

    var tab by rememberSaveable { mutableStateOf(DebugTab.MESH) }
    val listStates = DebugTab.entries.associateWith {
        rememberSaveable(it, saver = LazyListState.Saver) { LazyListState() }
    }

    BitchatScreenContainer(extendsBehindNavigationBar = true) {
        Column(modifier = Modifier.fillMaxSize()) {
            BitchatSheetTopBar(
                onClose = onDismiss,
                title = { BitchatSheetTitle(text = stringResource(R.string.debug_tools)) }
            )
            PaperSegmented(
                options = DebugTab.entries,
                selected = tab,
                onSelect = { tab = it },
                label = { stringResource(it.titleRes) },
                modifier = Modifier
                    .padding(horizontal = PaperSpacing.Screen)
                    .padding(top = 8.dp, bottom = 10.dp)
            )
            PaperSwap(tab) { shown ->
                val listState = listStates.getValue(shown)
                when (shown) {
                    DebugTab.MESH -> MeshTab(
                        listState, manager, meshService, graphState, traffic, knownPeerByAddress, knownNicknames
                    )
                    DebugTab.RADIO -> RadioTab(listState, manager)
                    // Bottom inset is handled by the list; a side navigation bar still needs room.
                    DebugTab.LOGS ->
                        Box(
                            Modifier.windowInsetsPadding(
                                WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal)
                            )
                        ) { LogsTab(manager) }
                    DebugTab.APP -> AppTab(listState)
                }
            }
        }
    }
}

/** Room under the last row of a debug tab. The list itself runs behind the navigation bar. */
internal fun debugListBottomPadding(navigationBar: Dp): Dp = 32.dp + navigationBar

@Composable
private fun TabList(state: LazyListState, content: LazyListScope.() -> Unit) {
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            bottom = debugListBottomPadding(
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            )
        ),
        content = content
    )
}

@Composable
private fun MeshTab(
    listState: LazyListState,
    manager: DebugSettingsManager,
    meshService: BluetoothMeshService,
    graphState: MeshGraphState,
    traffic: TrafficHistory,
    knownPeerByAddress: Map<String, String>,
    knownNicknames: Map<String, String>
) {
    val connectedDevices by manager.connectedDevices.collectAsStateWithLifecycle()
    val scanResults by manager.scanResults.collectAsStateWithLifecycle()
    val orderedScanResults = remember(scanResults) { scanResults.inStableOrder() }
    val arranged = rememberArrangedItems(connectedDevices to orderedScanResults) { (devices, results) ->
        devices.map { it.listKey } to results.map { it.deviceAddress }
    }
    val text = DebugMeshText(
        noDevices = stringResource(R.string.debug_no_connected_devices),
        noScanResults = stringResource(R.string.debug_no_scan_results)
    )
    val (shownDevices, shownScanResults) = arranged.current
    TabList(listState) {
        debugMeshTab(
            manager,
            meshService,
            graphState,
            traffic,
            shownDevices,
            shownScanResults,
            knownPeerByAddress,
            knownNicknames,
            text,
            arranged
        )
    }
}

@Composable
private fun RadioTab(listState: LazyListState, manager: DebugSettingsManager) {
    val connectedDevices by manager.connectedDevices.collectAsStateWithLifecycle()
    TabList(listState) { debugRadioTab(manager, connectedDevices) }
}

@Composable
private fun LogsTab(manager: DebugSettingsManager) {
    var source by rememberSaveable { mutableStateOf(DebugLogSource.MESH) }
    // One for both, as rows only fade into others within one list. The switch is at its top, so
    // there is no other place to come back to.
    val listState = rememberLazyListState()
    val formatTime = rememberLogTimeFormatter()
    val lines = when (source) {
        DebugLogSource.MESH -> {
            val messages by manager.debugMessages.collectAsStateWithLifecycle()
            remember(messages) { messages.toMeshLogLines() }
        }
        DebugLogSource.TOR -> {
            val log = remember { ArtiTorManager.getInstance().log }
            val torLines by log.lines.collectAsStateWithLifecycle(initialValue = remember { log.snapshot() })
            remember(torLines) { torLines.toTorLogLines() }
        }
    }
    val emptyText = stringResource(R.string.debug_log_empty)
    val arranged = rememberArrangedItems(source to lines) { (from, shown) -> from to shown.map { it.id } }
    val (shownSource, shownLines) = arranged.current
    TabList(listState) {
        debugLogsTab(
            manager = manager,
            source = shownSource,
            onSelectSource = { source = it },
            lines = shownLines,
            emptyText = emptyText,
            arranged = arranged,
            formatTime = formatTime
        )
    }
}

@Composable
private fun AppTab(listState: LazyListState) {
    val context = LocalContext.current
    val info by produceState<DistributionInfoProvider.DistributionInfo?>(null, context) {
        value = withContext(Dispatchers.IO) {
            runCatching { DistributionInfoProvider.inspect(context) }.getOrNull()
        }
    }
    TabList(listState) { debugAppTab(info) }
}

private data class PolledPeerLabels(
    val peerByAddress: Map<String, String>,
    val nicknames: Map<String, String>
)

/** The mesh service has no callbacks for these, so the screen polls while it is visible. */
private suspend fun pollDebugState(
    manager: DebugSettingsManager,
    meshService: BluetoothMeshService
): PolledPeerLabels = withContext(Dispatchers.Default) {
    val peerByAddress = meshService.getDeviceAddressToPeerMapping()
    val nicknames = meshService.getPeerNicknames()
    manager.updateConnectedDevices(
        meshService.connectionManager.getConnectedDeviceEntries().map { (address, isClient, rssi) ->
            val peerID = peerByAddress[address]
            ConnectedDevice(
                deviceAddress = address,
                peerID = peerID,
                nickname = peerID?.let { nicknames[it] },
                rssi = rssi,
                connectionType = if (isClient) ConnectionType.GATT_CLIENT else ConnectionType.GATT_SERVER,
                isDirectConnection = peerID?.let { meshService.getPeerInfo(it) }?.isDirectConnection == true
            )
        }
    )
    val knownPeers = WifiAwareController.knownPeers.value
    manager.updateWifiAwareDiscovered(
        WifiAwareController.discoveredPeers.value.associateWith { knownPeers[it] ?: "" }
    )
    manager.updateWifiAwareConnected(WifiAwareController.connectedPeers.value)
    manager.refreshTrafficStats()
    PolledPeerLabels(
        peerByAddress = peerByAddress,
        nicknames = nicknames.filterValues { it.isNotBlank() }
    )
}
