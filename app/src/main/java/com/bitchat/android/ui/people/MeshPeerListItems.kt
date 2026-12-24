package com.bitchat.android.ui.people

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.bridge.BridgedParticipant
import com.bitchat.android.chat.ConversationSummary
import com.bitchat.android.core.ui.component.paper.ArrangedItems
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.component.paper.withStrokeScale
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Stands in for the list while it has nothing to show, and says why. */
internal fun LazyListScope.peerListNoticeItem(notice: NetworkNoticeKind?, arranged: ArrangedItems<*>) {
    when (notice) {
        null -> Unit

        NetworkNoticeKind.LOADING ->
            item(key = "loading") {
                NetworkNotice(
                    icon = PaperIcons.MessageCircle,
                    title = stringResource(R.string.loading_conversations),
                    modifier = itemMotion(arranged),
                    isLoading = true
                )
            }

        NetworkNoticeKind.ERROR ->
            item(key = "error") {
                NetworkNotice(
                    icon = PaperIcons.TriangleAlert,
                    title = stringResource(R.string.conversation_storage_error),
                    modifier = itemMotion(arranged)
                )
            }

        NetworkNoticeKind.NO_RESULTS ->
            item(key = "no_results") {
                NetworkNotice(
                    icon = PaperIcons.SearchX,
                    title = stringResource(R.string.network_no_results),
                    modifier = itemMotion(arranged)
                )
            }

        NetworkNoticeKind.EMPTY ->
            item(key = "empty") {
                NetworkNotice(
                    icon = PaperIcons.MessagesSquare,
                    title = stringResource(R.string.no_one_connected),
                    modifier = itemMotion(arranged),
                    text = stringResource(R.string.no_conversations_yet)
                )
            }
    }
}

/** Conversations and favorites, which share one card. */
internal fun LazyListScope.conversationCardItems(
    conversations: List<ConversationSummary>,
    favorites: List<NetworkPerson>,
    arranged: ArrangedItems<*>,
    directPeerIDs: Set<String>,
    wifiAwarePeerIDs: Set<String>,
    viewModel: ChatViewModel,
    myFingerprint: String,
    actions: ConversationActions,
    onOpenPerson: (NetworkPerson) -> Unit
) {
    val firstCardRows = conversations.size + favorites.size
    itemsIndexed(
        items = conversations,
        key = { _, conversation -> "conversation:${conversation.conversationID}" },
        contentType = { _, _ -> "conversation" }
    ) { index, conversation ->
        ConversationItem(
            conversation = conversation,
            directPeerIDs = directPeerIDs,
            wifiAwarePeerIDs = wifiAwarePeerIDs,
            viewModel = viewModel,
            myFingerprint = myFingerprint,
            actions = actions,
            isFirst = index == 0,
            isLast = index == firstCardRows - 1,
            modifier = itemMotion(arranged)
        )
    }
    itemsIndexed(
        items = favorites,
        key = { _, person -> "favorite:${person.peerID}" },
        contentType = { _, _ -> "person" }
    ) { index, person ->
        val row = conversations.size + index
        NetworkCardRow(
            isFirst = row == 0,
            isLast = row == firstCardRows - 1,
            modifier = itemMotion(arranged)
        ) {
            NetworkPersonRow(
                person = person,
                draft = rememberConversationDraft(viewModel, person.peerID),
                onClick = { onOpenPerson(person) }
            )
        }
    }
}

/**
 * The named channels we joined. Each row asks [isSelected] and [unreadCount] itself, so that a
 * change redraws the rows and not the whole list.
 */
internal fun LazyListScope.joinedChannelItems(
    channels: List<String>,
    arranged: ArrangedItems<*>,
    isSelected: (String) -> Boolean,
    unreadCount: (String) -> Int,
    onOpen: (String) -> Unit,
    onLeave: (String) -> Unit
) {
    if (channels.isEmpty()) return
    item(key = "channels_label", contentType = "label") {
        NetworkSectionLabel(stringResource(R.string.channels), itemMotion(arranged))
    }
    itemsIndexed(
        items = channels,
        key = { _, channel -> "channel:$channel" },
        contentType = { _, _ -> "channel" }
    ) { index, channel ->
        NetworkCardRow(
            isFirst = index == 0,
            isLast = index == channels.lastIndex,
            modifier = itemMotion(arranged)
        ) {
            ChannelRow(
                channel = channel,
                isSelected = isSelected(channel),
                unreadCount = unreadCount(channel),
                onClick = { onOpen(channel) },
                onLeave = { onLeave(channel) }
            )
        }
    }
}

/** The people in range we have no conversation with yet. */
internal fun LazyListScope.nearbyPeopleItems(
    people: List<NetworkPerson>,
    arranged: ArrangedItems<*>,
    viewModel: ChatViewModel,
    onOpen: (NetworkPerson) -> Unit
) {
    if (people.isEmpty()) return
    item(key = "people_label", contentType = "label") {
        NetworkSectionLabel(
            text = stringResource(R.string.section_nearby),
            modifier = itemMotion(arranged),
            count = people.size,
            countDescription = stringResource(R.string.people_count_title, people.size)
        )
    }
    itemsIndexed(
        items = people,
        key = { _, person -> "person:${person.peerID}" },
        contentType = { _, _ -> "person" }
    ) { index, person ->
        NetworkCardRow(
            isFirst = index == 0,
            isLast = index == people.lastIndex,
            modifier = itemMotion(arranged)
        ) {
            NetworkPersonRow(
                person = person,
                draft = rememberConversationDraft(viewModel, person.peerID),
                onClick = { onOpen(person) }
            )
        }
    }
}

/** The people on other mesh islands, which a bridge connects to ours. */
internal fun LazyListScope.bridgedPeopleItems(people: List<BridgedParticipant>, arranged: ArrangedItems<*>) {
    if (people.isEmpty()) return
    item(key = "bridged_label", contentType = "label") {
        NetworkSectionLabel(
            text = stringResource(R.string.bridge_people_section_title),
            modifier = itemMotion(arranged),
            count = people.size,
            dotColor = LocalPaperPalette.current.accentPurple
        )
    }
    itemsIndexed(
        items = people,
        key = { _, participant -> "bridged:${participant.pubkey}" },
        contentType = { _, _ -> "bridged" }
    ) { index, participant ->
        NetworkCardRow(
            isFirst = index == 0,
            isLast = index == people.lastIndex,
            modifier = itemMotion(arranged)
        ) {
            BridgedPersonRow(participant)
        }
    }
}

/** The `#` of the channel being read, in the heavier cut that goes with its bold name. */
private val SelectedHash by lazy(LazyThreadSafetyMode.NONE) { PaperIcons.Hash.withStrokeScale(1.5f) }

@Composable
private fun ChannelRow(
    channel: String,
    isSelected: Boolean,
    unreadCount: Int,
    onClick: () -> Unit,
    onLeave: () -> Unit
) {
    val palette = LocalPaperPalette.current
    NetworkRow(
        avatar = {
            // The current channel's mark is solid ink at a heavier stroke; the others stay quiet.
            PaperRowIcon(
                icon = if (isSelected) SelectedHash else PaperIcons.Hash,
                tint = if (isSelected) palette.ink else palette.inkMuted
            )
        },
        onClick = onClick
    ) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Row(modifier = Modifier.weight(1f)) {
                NetworkName(
                    name = channel.removePrefix("#"),
                    isEmphasized = isSelected || unreadCount > 0
                )
            }
            PeerUnreadBadge(count = unreadCount, gap = 6.dp)
        }
        PaperIconButton(
            icon = PaperIcons.Close,
            contentDescription = stringResource(R.string.cd_leave_channel),
            onClick = onLeave,
            size = 32.dp,
            iconSize = 18.dp,
            flat = true,
            tint = palette.inkMuted
        )
    }
}

/** Someone on another mesh island. They take part in the public chat only, so no tap. */
@Composable
private fun BridgedPersonRow(person: BridgedParticipant) {
    val color = LocalPaperPalette.current.accentPurple
    NetworkRow(
        avatar = {
            PeerAvatar(
                name = person.displayName,
                color = color,
                badge = {
                    Icon(
                        imageVector = PaperIcons.Mesh,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = color
                    )
                }
            )
        }
    ) {
        NetworkName(name = person.displayName)
    }
}
