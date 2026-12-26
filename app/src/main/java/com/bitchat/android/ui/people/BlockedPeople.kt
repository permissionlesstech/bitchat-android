package com.bitchat.android.ui.people

import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.component.paper.ArrangedItems
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.chat.unknownPersonLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCardSlice
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.nostr.dm.AccountNostrConversations
import com.bitchat.android.services.DataManager
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Someone we blocked: by the fingerprint of their mesh identity, or else by one Nostr key. */
@Immutable
internal data class BlockedPerson(
    val fingerprint: String?,
    val pubkey: String?,
    /** Null when nobody told us one. */
    val name: String?
) {
    val key: String get() = fingerprint ?: pubkey.orEmpty()

    /** What tells them apart from others of the same name. */
    val shortID: String
        get() = fingerprint?.take(SHORT_FINGERPRINT_LENGTH)
            ?: pubkey?.let { AccountNostrConversations.shortNpub(it) ?: it.take(SHORT_FINGERPRINT_LENGTH) }
                .orEmpty()

    private companion object {
        const val SHORT_FINGERPRINT_LENGTH = 8
    }
}

/**
 * Everyone behind the two block lists, by name and those without one last. Blocking a person also
 * blocks the Nostr keys we know of them, which then do not count as someone else.
 */
internal fun blockedPeopleFrom(
    fingerprints: Set<String>,
    pubkeys: Set<String>,
    pubkeysOf: (fingerprint: String) -> Set<String>,
    nameOfFingerprint: (String) -> String?,
    nameOfPubkey: (String) -> String?
): List<BlockedPerson> {
    val people = fingerprints.map(String::lowercase).distinct()
        .map { BlockedPerson(fingerprint = it, pubkey = null, name = nameOfFingerprint(it)) }
    val covered = people.flatMapTo(HashSet()) { pubkeysOf(it.fingerprint.orEmpty()) }
    val others = (pubkeys.mapTo(LinkedHashSet(), String::lowercase) - covered)
        .map { BlockedPerson(fingerprint = null, pubkey = it, name = nameOfPubkey(it)) }
    return (people + others).sortedWith(
        compareBy<BlockedPerson> { it.name == null }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name.orEmpty() }
            .thenBy { it.key }
    )
}

/** Whether we blocked the other side of a private chat, kept up to date while shown. */
@Composable
internal fun rememberIsBlocked(peerID: String, viewModel: ChatViewModel): Boolean {
    val blockListVersion by DataManager.blockListVersionFlow.collectAsStateWithLifecycle()
    return remember(peerID, blockListVersion) { viewModel.isConversationBlocked(peerID) }
}

/** Everyone we blocked, kept up to date while shown. Empty until first read. */
@Composable
internal fun rememberBlockedPeople(viewModel: ChatViewModel): List<BlockedPerson> {
    val blockListVersion by DataManager.blockListVersionFlow.collectAsStateWithLifecycle()
    var people by remember { mutableStateOf(emptyList<BlockedPerson>()) }
    LaunchedEffect(blockListVersion) { people = viewModel.blockedPeople() }
    return people
}

/** The people we blocked, each with the way to unblock them. Nothing at all while there is nobody. */
internal fun LazyListScope.blockedPeopleItems(
    people: List<BlockedPerson>,
    arranged: ArrangedItems<*>,
    onUnblock: (BlockedPerson) -> Unit
) {
    if (people.isEmpty()) return
    item(key = "blocked") {
        PaperSectionHeader(
            text = stringResource(R.string.place_feed_settings_blocked),
            modifier = itemMotion(arranged)
                .padding(horizontal = PaperSpacing.Screen)
                .padding(top = PaperSpacing.Group)
        )
    }
    itemsIndexed(people, key = { _, person -> "blocked:${person.key}" }) { index, person ->
        PaperCardSlice(
            isFirst = index == 0,
            isLast = index == people.lastIndex,
            modifier = itemMotion(arranged)
        ) {
            Column {
                PaperReveal(index > 0) {
                    PaperDivider(startInset = PaperSpacing.Card + PeerAvatarSize + 14.dp)
                }
                BlockedPersonRow(person, onUnblock = { onUnblock(person) })
            }
        }
    }
}

@Composable
private fun BlockedPersonRow(person: BlockedPerson, onUnblock: () -> Unit) {
    val context = LocalContext.current
    // A Nostr key says who it is by itself, as everywhere else in the app.
    val name = person.name
        ?: person.shortID.takeIf { person.fingerprint == null }
        ?: unknownPersonLabel(context)
    val unblock = stringResource(R.string.person_unblock)
    val button: @Composable (Modifier) -> Unit = { modifier ->
        PaperButton(
            text = unblock,
            onClick = onUnblock,
            style = PaperButtonStyle.Tonal,
            compact = true,
            modifier = modifier.semantics { contentDescription = "$unblock $name" }
        )
    }
    // Beside large text the button would leave no room for the name.
    val isLargeText = LocalDensity.current.fontScale >= 1.5f
    PaperRow(
        title = name,
        subtitle = person.shortID.takeUnless { it == name },
        leading = {
            PeerAvatar(
                name = name,
                color = LocalPaperPalette.current.inkMuted,
                isOffline = true,
                modifier = Modifier.clearAndSetSemantics { }
            )
        },
        trailing = if (isLargeText) null else { { button(Modifier) } }
    )
    if (isLargeText) {
        button(Modifier.padding(start = PaperSpacing.Card + PeerAvatarSize + 14.dp, bottom = 12.dp))
    }
}
