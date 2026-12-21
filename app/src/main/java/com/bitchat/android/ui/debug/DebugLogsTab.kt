package com.bitchat.android.ui.debug

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.diagnostics.DebugMessage
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorLogLine
import com.bitchat.android.net.TorMode
import com.bitchat.android.ui.AboutHorizontalPadding
import com.bitchat.android.ui.SettingsToggleRow
import com.bitchat.android.ui.SheetRowHorizontal
import com.bitchat.android.ui.SheetRowLeadingGutter
import com.bitchat.android.ui.SheetRowLeadingSlot
import com.bitchat.android.ui.SheetRowVertical
import com.bitchat.android.ui.placefeed.PlaceFeedChoiceBar
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.torStatusDisplay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class DebugLogSource { MESH, TOR }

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
    formatTime: (Long) -> String
) {
    item(key = "log_source") {
        Box(Modifier.padding(start = AboutHorizontalPadding, end = AboutHorizontalPadding, top = 20.dp)) {
            PlaceFeedChoiceBar(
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
        Box(Modifier.padding(top = 12.dp)) {
            when (source) {
                DebugLogSource.MESH -> VerboseLoggingCard(manager)
                DebugLogSource.TOR -> TorStatusCard()
            }
        }
    }
    item(key = "log_header:$source") {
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
    debugCardItems(
        keyPrefix = "log:$source",
        items = lines,
        key = { it.id },
        emptyText = emptyText
    ) { index, line ->
        LogRow(line, isFirst = index == 0, isLast = index == lines.lastIndex, formatTime = formatTime)
    }
}

@Composable
private fun VerboseLoggingCard(manager: DebugSettingsManager) {
    val verbose by manager.verboseLoggingEnabled.collectAsStateWithLifecycle()
    DebugCard {
        SettingsToggleRow(
            icon = Icons.AutoMirrored.Filled.Article,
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
    val colorScheme = MaterialTheme.colorScheme
    DebugCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = SheetRowHorizontal, vertical = SheetRowVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SheetRowLeadingGutter)
        ) {
            Icon(
                imageVector = Icons.Filled.Security,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(SheetRowLeadingSlot)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.about_tor_title),
                    fontFamily = BitchatFontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface
                )
                val port = status.socksPort ?: tor.currentSocksAddress()?.port
                DebugCaption(
                    when {
                        status.mode == TorMode.OFF -> stringResource(R.string.debug_tor_off_hint)
                        status.state != ArtiTorManager.TorState.ERROR && port != null ->
                            stringResource(R.string.debug_tor_socks_fmt, port)
                        else -> stringResource(R.string.about_tor_route)
                    }
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .background(display.color, CircleShape)
                )
                Text(
                    text = display.label,
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = display.color
                )
            }
        }
    }
}

@Composable
private fun LogRow(
    line: DebugLogLine,
    isFirst: Boolean,
    isLast: Boolean,
    formatTime: (Long) -> String
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = SheetRowHorizontal,
                end = SheetRowHorizontal,
                top = if (isFirst) 14.dp else 3.dp,
                bottom = if (isLast) 14.dp else 3.dp
            ),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = remember(line.timestampMs, formatTime) { formatTime(line.timestampMs) },
            fontFamily = BitchatFontFamily,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = LocalBitchatPalette.current.textTertiary
        )
        Text(
            text = line.text,
            fontFamily = BitchatFontFamily,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = if (line.isError) colorScheme.error else colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}
