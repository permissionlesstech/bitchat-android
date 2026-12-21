package com.bitchat.android.ui.debug

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.diagnostics.DebugSettingsManager
import com.bitchat.android.ui.SheetRowHorizontal
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette

internal enum class TrafficGrouping { OVERALL, DEVICE, PEER }

/** Key of the single series shown by [TrafficGrouping.OVERALL]. */
internal const val OVERALL_KEY = ""

/** Seconds of history in a traffic chart. */
internal const val TRAFFIC_WINDOW = 60

/**
 * Turns running packet totals into packets per second for the last [window] samples.
 *
 * Counting from totals rather than reading the current rate means no packet is missed or counted
 * twice when a sample is a little early or late.
 */
internal class RateSampler(private val window: Int = TRAFFIC_WINDOW) {
    private var previous: Map<String, Long>? = null

    /** Newest sample last. A key disappears once it has been silent for the whole window. */
    var series: Map<String, List<Int>> = emptyMap()
        private set

    fun reset() {
        previous = null
        series = emptyMap()
    }

    fun sample(totals: Map<String, Long>): Map<String, List<Int>> {
        // The first sample only sets the baseline: older packets have no known time.
        val baseline = previous ?: totals
        previous = totals
        series = (series.keys + totals.keys).associateWith { key ->
            val delta = (totals[key] ?: 0L) - (baseline[key] ?: 0L)
            val history = series[key] ?: List(window) { 0 }
            history.drop(1) + delta.coerceAtLeast(0L).toInt()
        }.filterValues { values -> values.any { it > 0 } }
        return series
    }
}

/** One direction of traffic, split by whatever the user is grouping by. */
@Immutable
internal data class TrafficData(
    val series: Map<String, List<Int>> = emptyMap(),
    val lastMinute: Map<String, Int> = emptyMap(),
    val totals: Map<String, Long> = emptyMap(),
    val last15Minutes: Int = 0
)

/** A minute of traffic history that survives switching tabs and grouping. */
@Stable
internal class TrafficHistory {
    private val incomingSamplers = TrafficGrouping.entries.associateWith { RateSampler() }
    private val outgoingSamplers = TrafficGrouping.entries.associateWith { RateSampler() }

    var incoming by mutableStateOf(emptyMap<TrafficGrouping, TrafficData>())
        private set
    var outgoing by mutableStateOf(emptyMap<TrafficGrouping, TrafficData>())
        private set

    /** Drop stale samples and baseline when polling pauses (e.g. app backgrounded). */
    fun reset() {
        incomingSamplers.values.forEach(RateSampler::reset)
        outgoingSamplers.values.forEach(RateSampler::reset)
        incoming = emptyMap()
        outgoing = emptyMap()
    }

    /** Call once per second. Pass [refresh] = false when stats were already refreshed off-main. */
    fun sample(manager: DebugSettingsManager, refresh: Boolean = true) {
        if (refresh) manager.refreshTrafficStats()
        val stats = manager.relayStats.value

        fun data(
            samplers: Map<TrafficGrouping, RateSampler>,
            grouping: TrafficGrouping,
            totals: Map<String, Long>,
            lastMinute: Map<String, Int>,
            last15Minutes: Int = 0
        ) = grouping to TrafficData(
            series = samplers.getValue(grouping).sample(totals),
            lastMinute = lastMinute,
            totals = totals,
            last15Minutes = last15Minutes
        )

        incoming = mapOf(
            data(
                incomingSamplers, TrafficGrouping.OVERALL,
                mapOf(OVERALL_KEY to stats.totalIncomingCount),
                mapOf(OVERALL_KEY to stats.lastMinuteIncoming),
                stats.last15MinuteIncoming
            ),
            data(
                incomingSamplers, TrafficGrouping.DEVICE,
                manager.perDeviceIncomingTotal.value, manager.perDeviceIncomingLastMinute.value
            ),
            data(
                incomingSamplers, TrafficGrouping.PEER,
                manager.perPeerIncomingTotal.value, manager.perPeerIncomingLastMinute.value
            )
        )
        outgoing = mapOf(
            data(
                outgoingSamplers, TrafficGrouping.OVERALL,
                mapOf(OVERALL_KEY to stats.totalOutgoingCount),
                mapOf(OVERALL_KEY to stats.lastMinuteOutgoing),
                stats.last15MinuteOutgoing
            ),
            data(
                outgoingSamplers, TrafficGrouping.DEVICE,
                manager.perDeviceOutgoingTotal.value, manager.perDeviceOutgoingLastMinute.value
            ),
            data(
                outgoingSamplers, TrafficGrouping.PEER,
                manager.perPeerOutgoingTotal.value, manager.perPeerOutgoingLastMinute.value
            )
        )
    }
}

/** Title with the current rate, a one-minute bar chart, and a legend when split by key. */
@Composable
internal fun TrafficChart(
    title: String,
    overall: TrafficData,
    split: TrafficData?,
    colorFor: @Composable (String) -> Color,
    nameFor: (String) -> String,
    highlightedKey: String?,
    onToggleHighlight: (String) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val shown = split ?: overall
    val keys = shown.series.keys.sorted()
    val colors = keys.associateWith { key ->
        val base = if (key == OVERALL_KEY) colorScheme.primary else colorFor(key)
        // A highlighted key can fall silent and leave the chart; then nothing is dimmed.
        if (highlightedKey == null || highlightedKey !in keys || highlightedKey == key) base
        else base.copy(alpha = 0.25f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SheetRowHorizontal, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                fontFamily = BitchatFontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(
                    R.string.debug_traffic_rate_fmt,
                    overall.series[OVERALL_KEY]?.last() ?: 0
                ),
                fontFamily = BitchatFontFamily,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = colorScheme.primary
            )
        }
        Spacer(Modifier.height(2.dp))
        DebugCaption(
            stringResource(
                R.string.debug_traffic_counts_long_fmt,
                overall.lastMinute[OVERALL_KEY] ?: 0,
                overall.last15Minutes,
                overall.totals[OVERALL_KEY] ?: 0L
            )
        )
        Spacer(Modifier.height(4.dp))
        TrafficBars(keys = keys, series = shown.series, colors = colors)

        if (split != null) {
            keys.forEach { key ->
                TrafficLegendRow(
                    color = colors.getValue(key),
                    name = nameFor(key),
                    rate = split.series.getValue(key).last(),
                    lastMinute = split.lastMinute[key] ?: 0,
                    total = split.totals[key] ?: 0L,
                    onClick = { onToggleHighlight(key) }
                )
            }
        }
    }
}

@Composable
private fun TrafficBars(keys: List<String>, series: Map<String, List<Int>>, colors: Map<String, Color>) {
    val baseline = MaterialTheme.colorScheme.outline
    val stackTotals = List(TRAFFIC_WINDOW) { i -> keys.sumOf { series.getValue(it)[i] } }
    val peak = stackTotals.max()

    // Always laid out, so the card keeps its height when traffic starts and stops.
    Text(
        text = stringResource(R.string.debug_traffic_peak_fmt, peak),
        fontFamily = BitchatFontFamily,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        color = LocalBitchatPalette.current.textTertiary,
        textAlign = TextAlign.End,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(2.dp))
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
    ) {
        val slot = size.width / TRAFFIC_WINDOW
        val gap = 1.dp.toPx()
        drawLine(
            color = baseline,
            start = Offset(0f, size.height),
            end = Offset(size.width, size.height),
            strokeWidth = 1.dp.toPx()
        )
        if (peak == 0) return@Canvas
        for (i in 0 until TRAFFIC_WINDOW) {
            var top = size.height
            keys.forEach { key ->
                val barHeight = size.height * series.getValue(key)[i] / peak
                if (barHeight > 0f) {
                    top -= barHeight
                    drawRect(
                        color = colors.getValue(key),
                        topLeft = Offset(i * slot, top),
                        size = Size(slot - gap, barHeight)
                    )
                }
            }
        }
    }
}

@Composable
private fun TrafficLegendRow(
    color: Color,
    name: String,
    rate: Int,
    lastMinute: Int,
    total: Long,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(top = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(10.dp)
                .background(color, RoundedCornerShape(2.dp))
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                fontFamily = BitchatFontFamily,
                fontSize = 13.sp,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            DebugCaption(stringResource(R.string.debug_traffic_counts_fmt, lastMinute, total))
        }
        Text(
            text = stringResource(R.string.debug_traffic_rate_fmt, rate),
            fontFamily = BitchatFontFamily,
            fontSize = 13.sp,
            color = colorScheme.onSurfaceVariant
        )
    }
}
