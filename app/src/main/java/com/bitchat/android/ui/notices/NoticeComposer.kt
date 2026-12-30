package com.bitchat.android.ui.notices

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.board.BoardWire
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.notices.NoticeDraft
import com.bitchat.android.ui.composer.ComposerReach
import com.bitchat.android.ui.composer.ReachKind
import com.bitchat.android.ui.placefeed.ChoiceChip
import com.bitchat.android.ui.placefeed.PlaceFeedChip
import com.bitchat.android.ui.placefeed.PlaceFeedHorizontalPadding
import com.bitchat.android.ui.placefeed.PostByteCounter
import com.bitchat.android.ui.placefeed.PostErrorCard
import com.bitchat.android.ui.placefeed.PostField
import com.bitchat.android.ui.placefeed.SendButton
import com.bitchat.android.ui.placefeed.expiryMenuLabel
import com.bitchat.android.ui.placefeed.label
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Place Feed's docked composer, with the two choices a notice has: how long it stays, and urgent. */
@Composable
internal fun NoticeComposer(
    draft: NoticeDraft,
    /** Warns that posting removes our oldest notice. */
    replacesOldest: Boolean,
    @StringRes error: Int?,
    onDismissError: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Column(modifier.fillMaxWidth().background(palette.paper)) {
        PaperDivider()
        PostErrorCard(error = error, onDismiss = onDismissError)
        AnimatedVisibility(
            visible = replacesOldest && draft.canSend,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Text(
                text = stringResource(R.string.notices_replaces_oldest),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                modifier = Modifier
                    .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PlaceFeedHorizontalPadding, end = PlaceFeedHorizontalPadding, top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChoiceChip(
                text = draft.lifetime.label(),
                selected = false,
                menuTitle = stringResource(R.string.place_feed_expiry_title),
                options = NoticeDraft.LIFETIMES,
                chosen = draft.lifetime,
                optionLabel = { expiryMenuLabel(it) },
                onChoose = { draft.lifetime = it },
                icon = PaperIcons.Timer
            )
            PlaceFeedChip(
                text = stringResource(R.string.place_feed_tag_urgent),
                selected = draft.isUrgent,
                restingColor = palette.sunken,
                role = Role.Checkbox,
                onClick = { draft.isUrgent = !draft.isUrgent }
            )
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                PostByteCounter(draft.text, BoardWire.MAX_CONTENT_BYTES)
            }
        }
        PostField(
            text = draft.text,
            onTextChange = { draft.text = it },
            maxBytes = BoardWire.MAX_CONTENT_BYTES,
            placeholder = stringResource(R.string.notices_composer_placeholder),
            reach = ComposerReach(
                kind = if (draft.isUrgent) ReachKind.UrgentNotice else ReachKind.Notice,
                title = stringResource(R.string.bridge_scope_nearby_only),
                detail = stringResource(R.string.notices_empty_body)
            )
        ) {
            SendButton(enabled = draft.canSend, onClick = onSend)
        }
    }
}
