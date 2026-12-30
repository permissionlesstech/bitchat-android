package com.bitchat.android.ui.geohash

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.nostr.geohash.GeohashActivitySnapshot
import com.bitchat.android.nostr.geohash.GeohashChannelActivity
import com.bitchat.android.nostr.geohash.estimateDistinctPeople
import com.bitchat.android.ui.globe.GlobeActivityColors
import com.bitchat.android.ui.globe.compactCount
import com.bitchat.android.ui.globe.markerColor
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.util.RtlBidiHelper

/** A glyph and a count: counts are machine values, so they are mono. */
@Composable
internal fun GeohashStat(
    icon: ImageVector,
    value: String,
    tint: Color = LocalPaperPalette.current.inkFaint,
    textColor: Color = LocalPaperPalette.current.ink
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        // Digits change in place; only a wider or narrower number has to make room.
        PaperSwap(value, contentKey = { it.length }) { shown ->
            Text(
                text = shown,
                style = PaperType.monoValue,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                color = textColor
            )
        }
    }
}

/**
 * The liveliest conversation nested inside [geohash], offered as a one-tap jump when the
 * selection itself is quieter. Chats rank above heartbeats.
 */
internal fun busiestInside(snapshot: GeohashActivitySnapshot, geohash: String): GeohashChannelActivity? {
    if (geohash.isEmpty()) return null
    val selectedMessages = snapshot.channel(geohash)?.messages ?: 0
    return snapshot.channels
        .filter { it.geohash.length > geohash.length && it.geohash.startsWith(geohash) && it.messages > selectedMessages }
        .maxWithOrNull(compareBy<GeohashChannelActivity> { it.messages }.thenBy { it.people })
}

/** `41/h`, in the units of the user's language. */
@Composable
private fun messagesPerHour(count: Int): String =
    RtlBidiHelper.isolate(stringResource(R.string.globe_messages_per_hour, compactCount(count)))

/** Heat dot, people and messages/hour — the same encoding as the marker on the globe. */
@Composable
internal fun GeohashActivityLine(
    channel: GeohashChannelActivity,
    colors: GlobeActivityColors,
    modifier: Modifier = Modifier
) {
    val description = stringResource(R.string.cd_channel_activity, channel.people, channel.messages)
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperDot(color = markerColor(channel.messages, colors))
        Spacer(Modifier.width(10.dp))
        GeohashStat(PaperIcons.User, compactCount(channel.people))
        MessagesStat(channel.messages)
    }
}

/** How much is written in a channel, after its people. Nothing at all while nobody writes. */
@Composable
private fun MessagesStat(messages: Int) {
    PaperReveal(messages.takeIf { it > 0 }, style = PaperRevealStyle.Inline) { count ->
        Box(Modifier.padding(start = 10.dp)) {
            GeohashStat(PaperIcons.MessageCircle, messagesPerHour(count))
        }
    }
}

@Composable
internal fun PickerClusterList(
    geohashes: List<String>,
    snapshot: GeohashActivitySnapshot,
    colors: GlobeActivityColors,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val channels = remember(geohashes, snapshot) {
        geohashes.mapNotNull(snapshot::channel).sortedByDescending { it.people }
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GeohashStat(
                PaperIcons.Layers,
                compactCount(channels.size),
                tint = palette.ink
            )
            Spacer(Modifier.width(14.dp))
            GeohashStat(PaperIcons.User, compactCount(estimateDistinctPeople(channels)))
            Spacer(Modifier.weight(1f))
            PaperIconButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(R.string.cd_close),
                onClick = onDismiss,
                size = 36.dp,
                iconSize = 18.dp,
                elevated = false,
                container = palette.sunken
            )
        }
        Spacer(Modifier.height(8.dp))
        PaperRevealRows(channels.take(MAX_CLUSTER_ROWS), itemKey = { it.geohash }, dividerInset = 28.dp) { channel ->
            GeohashActivityRow(channel, colors, onClick = { onPick(channel.geohash) })
        }
    }
}

private const val MAX_CLUSTER_ROWS = 4

@Composable
internal fun GeohashActivityRow(
    channel: GeohashChannelActivity,
    colors: GlobeActivityColors,
    leadingIcon: ImageVector? = null,
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(PaperShapes.Well)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = markerColor(channel.messages, colors), modifier = Modifier.size(16.dp))
        } else {
            PaperDot(color = markerColor(channel.messages, colors), size = 10.dp)
        }
        Text(
            text = RtlBidiHelper.isolateLtr("#${channel.geohash}"),
            style = PaperType.monoValue,
            fontWeight = FontWeight.Medium,
            fontSize = 15.sp,
            color = palette.ink,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        GeohashStat(PaperIcons.User, compactCount(channel.people))
        MessagesStat(channel.messages)
        Spacer(Modifier.width(10.dp))
        Icon(
            PaperIcons.ArrowRight,
            contentDescription = null,
            tint = palette.inkFaint,
            modifier = Modifier.size(16.dp)
        )
    }
}
