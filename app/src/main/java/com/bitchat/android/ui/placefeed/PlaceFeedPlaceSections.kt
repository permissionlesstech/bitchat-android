package com.bitchat.android.ui.placefeed

import com.bitchat.android.core.ui.LocationSearchRow
import com.bitchat.android.core.ui.lastShown
import com.bitchat.android.ui.geohash.levelName
import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/** The place chat has open right now. */
@Composable
internal fun ActiveChannelSection(
    channel: PlaceFeedTarget,
    current: PlaceFeedTarget?,
    onPick: (PlaceFeedTarget) -> Unit
) {
    PlaceFeedSection(
        label = stringResource(R.string.place_feed_picker_active),
        modifier = Modifier.selectableGroup()
    ) {
        PlaceRow(
            title = channel.locationName ?: stringResource(R.string.place_feed_picker_active_channel),
            subtitle = RtlBidiHelper.isolateLtr("#${channel.geohash}"),
            icon = PaperIcons.Globe,
            selected = current?.geohash == channel.geohash,
            onClick = { onPick(channel) }
        )
    }
}

/** The cells around the user, or what is missing to find them. */
@Composable
internal fun NearbySection(
    current: PlaceFeedTarget?,
    locationAvailable: Boolean,
    nearby: List<GeohashChannel>,
    locationNames: Map<GeohashChannelLevel, String>,
    locationBlocker: PlaceFeedLocationBlocker,
    onEnableLocation: () -> Unit,
    onRetryLocation: () -> Unit,
    onPick: (PlaceFeedTarget) -> Unit
) {
    PlaceFeedSection(
        label = stringResource(R.string.place_feed_picker_nearby),
        modifier = Modifier.selectableGroup()
    ) {
        val block = when {
            !locationAvailable -> NearbyBlock.ASK
            nearby.isEmpty() -> NearbyBlock.SEARCHING
            else -> NearbyBlock.PLACES
        }
        val shownBlocker = lastShown(locationBlocker.takeIf { block == NearbyBlock.ASK })
        // Together, so that names from before location was switched off never end up on
        // other places.
        val (shownPlaces, shownNames) = lastShown((nearby to locationNames).takeIf { nearby.isNotEmpty() })
            ?: (nearby to locationNames)
        PaperSwap(block) { shown ->
            Column {
                when (shown) {
                    NearbyBlock.ASK -> EnableLocationRow(
                        title = stringResource(R.string.place_feed_enable_location),
                        subtitle = stringResource((shownBlocker ?: locationBlocker).description),
                        onClick = onEnableLocation
                    )
                    NearbyBlock.SEARCHING -> LocationSearchRow(
                        text = stringResource(R.string.place_feed_picker_locating),
                        onRetry = onRetryLocation
                    )
                    NearbyBlock.PLACES -> shownPlaces.forEachIndexed { index, channel ->
                        if (index > 0) PlaceFeedRowDivider()
                        val name = shownNames[channel.level]
                        PlaceRow(
                            title = name ?: levelName(channel.level),
                            subtitle = RtlBidiHelper.isolateLtr("#${channel.geohash}"),
                            caption = if (name != null) levelName(channel.level) else null,
                            icon = PaperIcons.MapPin,
                            selected = current?.geohash == channel.geohash,
                            onClick = {
                                onPick(
                                    PlaceFeedTarget(
                                        geohash = channel.geohash,
                                        locationName = name,
                                        isLiveDerived = true,
                                        isTeleported = false
                                    )
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

/** What the nearby section has to show. */
private enum class NearbyBlock { ASK, SEARCHING, PLACES }

@Composable
internal fun BookmarksSection(
    current: PlaceFeedTarget?,
    bookmarks: List<String>,
    bookmarkNames: Map<String, String>,
    onPick: (PlaceFeedTarget) -> Unit
) {
    PlaceFeedSection(
        label = stringResource(R.string.place_feed_picker_bookmarks),
        modifier = Modifier.selectableGroup()
    ) {
        bookmarks.forEachIndexed { index, geohash ->
            if (index > 0) PlaceFeedRowDivider()
            val name = bookmarkNames[geohash]
            PlaceRow(
                title = name ?: RtlBidiHelper.isolateLtr("#$geohash"),
                subtitle = if (name != null) RtlBidiHelper.isolateLtr("#$geohash") else null,
                icon = PaperIcons.Bookmark,
                selected = current?.geohash == geohash,
                onClick = {
                    onPick(
                        PlaceFeedTarget(
                            geohash = geohash,
                            locationName = name,
                            isLiveDerived = false,
                            isTeleported = true
                        )
                    )
                }
            )
        }
    }
}

/**
 * A place to read: a glyph, a sans title, and the geohash as a mono value. The selected place's
 * glyph turns ink, its title bold, and it carries a check, the mark every pick-one list here uses.
 */
@Composable
private fun PlaceRow(
    title: String,
    subtitle: String?,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    caption: String? = null
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PaperRowIcon(icon = icon, tint = if (selected) palette.ink else palette.inkMuted)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PaperSwap(title) { shown ->
                Text(
                    text = shown,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else null,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (subtitle != null || caption != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = PaperType.monoValue,
                            color = palette.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    PaperReveal(caption, style = PaperRevealStyle.Inline) { shown ->
                        MonoLabel(text = shown, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
        // Every place but one is without it, and has its room for the name.
        if (selected) {
            Icon(
                imageVector = PaperIcons.Check,
                contentDescription = null,
                tint = palette.ink,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** "Use my location": an action row, so it ends in a chevron rather than a selection mark. */
@Composable
private fun EnableLocationRow(title: String, subtitle: String, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    PaperRow(
        title = title,
        subtitle = subtitle,
        leading = { PaperRowIcon(icon = PaperIcons.MapPin) },
        trailing = {
            Icon(
                imageVector = PaperIcons.ChevronRight,
                contentDescription = null,
                tint = palette.inkFaint,
                modifier = Modifier.size(20.dp)
            )
        },
        onClick = onClick
    )
}
