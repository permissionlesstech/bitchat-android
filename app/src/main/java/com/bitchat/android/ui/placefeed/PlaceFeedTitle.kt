package com.bitchat.android.ui.placefeed

import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * Title slot: `#geohash ▾` over a one-line status. Tapping it opens the place picker.
 *
 * The geohash is the place's name here, so it is set as a machine value (mono) at title size; the
 * human part (the place name and whether it is nearby or teleported) sits underneath in the muted
 * sans. The pressed pill bleeds [TitlePillBleed] past the content on each side and is offset
 * back, so the title still starts where every other sheet's title does.
 */
@Composable
internal fun PlaceTitle(
    place: PlaceFeedTarget?,
    locating: Boolean,
    onClick: (() -> Unit)?
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .offset(x = -TitlePillBleed)
            .clip(PaperShapes.Well)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        onClickLabel = stringResource(R.string.place_feed_switch_place),
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = TitlePillBleed, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_spec_place_feed),
            contentDescription = null,
            tint = palette.ink,
            modifier = Modifier.size(24.dp)
        )
        PaperSwap(
            state = place to locating,
            modifier = Modifier.weight(1f, fill = false),
            contentKey = { it.first?.geohash }
        ) { (shownPlace, isLocating) ->
            PlaceName(place = shownPlace, locating = isLocating)
        }
    }
}

/** The place and its status, for [PlaceTitle]. */
@Composable
private fun PlaceName(place: PlaceFeedTarget?, locating: Boolean) {
    val palette = LocalPaperPalette.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = place?.let { RtlBidiHelper.isolateLtr("#${it.geohash}") } ?: stringResource(R.string.place_feed_title),
                style = if (place != null) {
                    PlaceFeedTitleStyle.copy(fontFamily = BitchatFontFamily, letterSpacing = 0.sp)
                } else {
                    PlaceFeedTitleStyle
                },
                fontSize = 18.sp,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (place != null) {
                Icon(
                    imageVector = PaperIcons.ChevronDown,
                    contentDescription = null,
                    tint = palette.inkFaint,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        val subtitle = when {
            place == null && locating -> stringResource(R.string.place_feed_scope_live)
            place == null -> stringResource(R.string.place_feed_choose_place)
            place.isLiveDerived -> place.locationName?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.place_feed_scope_live)
            else -> place.locationName?.takeIf { it.isNotBlank() }
        }
        // "teleported" is never the part that gets cut: a long place name gives way first.
        val teleported = place != null && !place.isLiveDerived
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            if (teleported) {
                Text(
                    text = if (subtitle != null) {
                        " · " + stringResource(R.string.place_feed_scope_remote)
                    } else {
                        stringResource(R.string.place_feed_scope_remote)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/** How far the title's pressed pill extends past its content on each side. */
private val TitlePillBleed = 6.dp
