package com.bitchat.android.ui.debug

import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.component.paper.ArrangedItems
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.diagnostics.DebugMessage
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorLogLine
import com.bitchat.android.net.TorMode
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.torStatusDisplay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class DebugLogSource { MESH, TOR }

/** Log lines run to hundreds of rows, so they are set a size below other machine values. */
private val LogLineStyle = PaperType.monoValue.copy(fontSize = 11.sp, lineHeight = 16.sp)

@Immutable
internal data class DebugLogLine(
    val id: Long,
    val timestampMs: Long,
    val text: String,
    val isError: Boolean = false
)

internal fun List<DebugMessage>.toMeshLogLines(): List<DebugLogLine> =
    asReversed().map { DebugLogLine(it.id, it.timestamp.time, it.content) }

internal fun List<TorLogLine>.toTorLogLines(): List<DebugLogLine> =
    asReversed().map { DebugLogLine(it.id, it.timestampMs, it.text, it.isError) }

@Composable
internal fun rememberLogTimeFormatter(): (Long) -> String {
    val format = remember { SimpleDateFormat("HH:mm:ss", Locale.ROOT) }
    return remember(format) { { timestampMs -> format.format(Date(timestampMs)) } }
}

/** [lines] newest first, so the latest event is visible without scrolling. */
internal fun LazyListScope.debugLogsTab(
    manager: DebugSettingsManager,
    source: DebugLogSource,
    onSelectSource: (DebugLogSource) -> Unit,
    lines: List<DebugLogLine>,
    emptyText: String,
    arranged: ArrangedItems<*>,
    formatTime: (Long) -> String
) {
    item(key = "log_source") {
        Box(itemMotion(arranged).padding(start = PaperSpacing.Screen, end = PaperSpacing.Screen, top = PaperSpacing.Group)) {
            PaperSegmented(
                options = DebugLogSource.entries,
                selected = source,
                label = {
                    when (it) {
                        DebugLogSource.MESH -> stringResource(R.string.debug_log_mesh)
                        DebugLogSource.TOR -> stringResource(R.string.debug_log_tor)
                    }
                },
                onSelect = onSelectSource
            )
        }
    }
    item(key = "log_control:$source") {
        Box(itemMotion(arranged).padding(top = 12.dp)) {
            when (source) {
                DebugLogSource.MESH -> VerboseLoggingCard(manager)
                DebugLogSource.TOR -> TorStatusCard()
            }
        }
    }
    item(key = "log_header") {
        Box(itemMotion(arranged)) {
            DebugSectionHeader(
                label = stringResource(R.string.debug_debug_console),
                actionLabel = stringResource(R.string.debug_clear),
                actionEnabled = lines.isNotEmpty(),
                onAction = {
                    when (source) {
                        DebugLogSource.MESH -> manager.clearDebugMessages()
                        DebugLogSource.TOR -> ArtiTorManager.getInstance().log.clear()
                    }
                }
            )
        }
    }
    debugCardItems(
        keyPrefix = "log:$source",
        items = lines,
        key = { it.id },
        emptyText = emptyText,
        arranged = arranged
    ) { index, line ->
        LogRow(line, isFirst = index == 0, isLast = index == lines.lastIndex, formatTime = formatTime)
    }
}

@Composable
private fun VerboseLoggingCard(manager: DebugSettingsManager) {
    val verbose by manager.verboseLoggingEnabled.collectAsStateWithLifecycle()
    DebugCard {
        PaperToggleRow(
            icon = PaperIcons.Terminal,
            title = stringResource(R.string.debug_verbose_logging),
            subtitle = stringResource(R.string.debug_verbose_hint),
            checked = verbose,
            onCheckedChange = manager::setVerboseLoggingEnabled
        )
    }
}

@Composable
private fun TorStatusCard() {
    val tor = remember { ArtiTorManager.getInstance() }
    val status by tor.statusFlow.collectAsStateWithLifecycle()
    val display = torStatusDisplay(status)
    DebugCard {
        val port = (status.socksPort ?: tor.currentSocksAddress()?.port)?.takeIf { it > 0 }
        PaperRow(
            title = stringResource(R.string.about_tor_title),
            subtitle = when {
                status.mode == TorMode.OFF -> stringResource(R.string.debug_tor_off_hint)
                status.state != ArtiTorManager.TorState.ERROR && port != null ->
                    stringResource(R.string.debug_tor_socks_fmt, port)
                else -> stringResource(R.string.about_tor_route)
            },
            modifier = Modifier.semantics(mergeDescendants = true) {},
            leading = { PaperRowIcon(icon = PaperIcons.ShieldCheck) },
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PaperDot(color = display.color)
                    Text(
                        text = display.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = display.color
                    )
                }
            }
        )
    }
}

@Composable
private fun LogRow(
    line: DebugLogLine,
    isFirst: Boolean,
    isLast: Boolean,
    formatTime: (Long) -> String
) {
    val palette = LocalPaperPalette.current
    val spec = tween<Dp>(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
    val top by animateDpAsState(if (isFirst) 14.dp else 3.dp, spec, label = "logRowTop")
    val bottom by animateDpAsState(if (isLast) 14.dp else 3.dp, spec, label = "logRowBottom")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PaperSpacing.Card, end = PaperSpacing.Card, top = top, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = remember(line.timestampMs, formatTime) { formatTime(line.timestampMs) },
            style = LogLineStyle,
            color = palette.inkFaint
        )
        Text(
            text = line.text,
            style = LogLineStyle,
            color = if (line.isError) palette.accentRed else palette.ink,
            modifier = Modifier.weight(1f)
        )
    }
}
