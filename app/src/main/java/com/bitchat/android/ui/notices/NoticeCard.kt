package com.bitchat.android.ui.notices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.onHoldAnywhere
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.notices.Notice
import com.bitchat.android.ui.message.openMessageUrl
import com.bitchat.android.ui.placefeed.PlaceFeedMetaItem
import com.bitchat.android.ui.placefeed.PlaceFeedMetaLine
import com.bitchat.android.ui.placefeed.PostMenuButton
import com.bitchat.android.ui.placefeed.postTextWithLinks
import com.bitchat.android.ui.placefeed.relativeTimeLabel
import com.bitchat.android.ui.placefeed.remainingLabel
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.util.toHexString

internal class NoticeActions(
    val onCopy: () -> Unit,
    val onHide: () -> Unit,
    val onDelete: () -> Unit,
    val onBlock: () -> Unit
)

/** A notice, set like a Place Feed post without a thread. Holding it opens the menu behind "⋯". */
@Composable
internal fun NoticeCard(
    notice: Notice,
    actions: NoticeActions,
    nowSeconds: Long,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val context = LocalContext.current
    val menu = remember { mutableStateOf(false) }
    val name = notice.authorName()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .paperCard(shape = PaperShapes.Card, elevation = PaperElevation.Raised)
            .onHoldAnywhere(stringResource(R.string.place_feed_more_actions)) { menu.value = true }
            .padding(start = PaperSpacing.Card, end = 8.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PaperDot(color = notice.authorTint(), size = 9.dp)
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp).weight(1f)
                )
                Text(
                    text = relativeTimeLabel(notice.createdAtSeconds, nowSeconds),
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                    color = palette.inkFaint,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp)
                )
                PostMenuButton(menu = menu, actions = notice.menuActions(name, actions))
            }
            PlaceFeedMetaLine(
                items = buildList {
                    if (notice.isOwn) {
                        add(PlaceFeedMetaItem(stringResource(R.string.place_feed_tag_you), palette.accentOrange))
                    }
                    if (notice.post.isUrgent) {
                        add(PlaceFeedMetaItem(stringResource(R.string.place_feed_tag_urgent), palette.accentRed))
                    }
                    // The clock ticks slowly: a notice from a moment ago must not have longer than it was given.
                    val remaining = remainingLabel(
                        notice.expiresAtSeconds, maxOf(nowSeconds, notice.createdAtSeconds)
                    )
                    add(PlaceFeedMetaItem(stringResource(R.string.place_feed_tag_fades, remaining)))
                },
                modifier = Modifier.padding(end = 8.dp)
            )
        }
        Text(
            text = remember(notice.post.content, palette.link, context) {
                postTextWithLinks(notice.post.content, palette.link) { openMessageUrl(context, it) }
            },
            style = ChatVisualTokens.MessageBodyStyle,
            color = palette.ink,
            modifier = Modifier.padding(end = 8.dp)
        )
    }
}

@Composable
internal fun Notice.menuActions(name: String, actions: NoticeActions): List<PaperMenuAction> = buildList {
    add(PaperMenuAction(stringResource(R.string.place_feed_copy_text), PaperIcons.Copy, onClick = actions.onCopy))
    if (isOwn) {
        add(PaperMenuAction(stringResource(R.string.place_feed_action_delete), PaperIcons.Trash, true, onClick = actions.onDelete))
        return@buildList
    }
    add(PaperMenuAction(stringResource(R.string.notices_hide), PaperIcons.EyeOff, onClick = actions.onHide))
    if (authorFingerprint != null) {
        add(PaperMenuAction(stringResource(R.string.action_block_title, name), PaperIcons.Ban, true, onClick = actions.onBlock))
    }
}

/** The name they went by when they wrote it. It is not proof of who they are. */
@Composable
internal fun Notice.authorName(): String =
    post.authorNickname.trim().ifEmpty { stringResource(R.string.unknown) }

/** Someone we know has the colour of their messages; a stranger one that stays the same. */
@Composable
private fun Notice.authorTint(): Color {
    val palette = LocalPaperPalette.current
    if (isOwn) return palette.accentOrange
    val identity = authorFingerprint?.let(PeerIdentity::fingerprint)
        ?: PeerIdentity.fingerprint(post.authorSigningKey.toHexString())
    return colorForPeer(identity, palette)
}
