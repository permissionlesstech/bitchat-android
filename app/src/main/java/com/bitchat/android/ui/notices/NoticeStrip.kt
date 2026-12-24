package com.bitchat.android.ui.notices

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperBadge
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.notices.Notice
import com.bitchat.android.notices.NoticesState
import com.bitchat.android.ui.settings.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * The only thing that announces notices: a line under the header of the nearby chat for as long as
 * there are ones that were not seen yet. Shows the first of [new], and how many there are.
 */
@Composable
internal fun NoticeStrip(new: List<Notice>, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val notice = new.firstOrNull() ?: return
    val palette = LocalPaperPalette.current
    val style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
    Column(modifier.fillMaxWidth().background(palette.paper.copy(alpha = 0.95f))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    onClickLabel = stringResource(R.string.notices_title),
                    role = Role.Button,
                    onClick = onOpen
                )
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(start = PaperSpacing.Card, end = PaperSpacing.Card),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PaperRowIcon(icon = PaperIcons.Megaphone, modifier = Modifier.padding(end = 6.dp))
            if (notice.post.isUrgent) {
                Text(stringResource(R.string.place_feed_tag_urgent), style = style, color = palette.accentRed, maxLines = 1)
            }
            Text(
                text = stringResource(R.string.notices_strip, notice.authorName(), notice.summary),
                style = style,
                color = palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (new.size > 1) PaperBadge(text = new.size.toString())
            Icon(
                imageVector = PaperIcons.ChevronRight,
                contentDescription = null,
                tint = palette.inkFaint,
                modifier = Modifier.size(16.dp)
            )
        }
        PaperDivider()
    }
}

/** The way to the notices from Channels. */
@Composable
internal fun NoticesRow(state: NoticesState, onOpen: () -> Unit) {
    PaperRow(
        title = stringResource(R.string.notices_title),
        subtitle = if (state.othersCount > 0) {
            pluralStringResource(R.plurals.notices_from_others, state.othersCount, state.othersCount)
        } else {
            stringResource(R.string.notices_channels_subtitle)
        },
        leading = { PaperRowIcon(icon = PaperIcons.Megaphone) },
        trailing = { RowChevron() },
        onClick = onOpen
    )
}
