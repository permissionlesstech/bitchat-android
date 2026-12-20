package com.bitchat.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonSearch
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.polished.EmptyState
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.R
import com.bitchat.android.ui.theme.LocalBitchatPalette
import java.util.*

/**
 * Geohash people list: avatar-led rows on grouped cards, split by how each person arrived.
 */

data class GeoPerson(
    val id: String,           // pubkey hex (lowercased) - matches iOS
    val displayName: String,  // nickname with #suffix - matches iOS
    val lastSeen: Date        // activity timestamp - matches iOS
)

@Composable
fun GeohashPeopleList(
    viewModel: ChatViewModel,
    onTapPerson: () -> Unit,
    modifier: Modifier = Modifier,
    excludedIdentityAliases: Set<String> = emptySet()
) {
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val selectedLocationChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val isTeleported by viewModel.isTeleported.collectAsStateWithLifecycle()
    val teleportedGeo by viewModel.teleportedGeo.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val unreadPrivateMessages by viewModel.unreadPrivateMessages.collectAsStateWithLifecycle()

    val palette = LocalBitchatPalette.current
    val colorScheme = MaterialTheme.colorScheme
    val currentGeohash = (selectedLocationChannel as? com.bitchat.android.geohash.ChannelID.Location)
        ?.channel?.geohash
    val derivedSelfIdentity by produceState<Pair<String, String?>?>(
        initialValue = currentGeohash?.let { geo ->
            geo to com.bitchat.android.nostr.NostrIdentityBridge
                .getCachedIdentity(geo)
                ?.publicKeyHex
                ?.lowercase(Locale.ROOT)
        },
        key1 = currentGeohash
    ) {
        if (currentGeohash == null) {
            value = null
            return@produceState
        }
        val cachedHex = com.bitchat.android.nostr.NostrIdentityBridge
            .getCachedIdentity(currentGeohash)
            ?.publicKeyHex
            ?.lowercase(Locale.ROOT)
        // Immediately bind state to the newly selected channel so a previous channel's pubkey
        // can never appear as self while a cold derivation runs on Dispatchers.IO.
        value = currentGeohash to cachedHex
        if (cachedHex != null) return@produceState

        val derivedHex = try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.bitchat.android.nostr.NostrIdentityBridge.deriveIdentity(
                    forGeohash = currentGeohash,
                    context = viewModel.getApplication()
                ).publicKeyHex.lowercase(Locale.ROOT)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("GeohashPeopleList", "Failed to derive identity: ${e.message}")
            null
        }
        value = currentGeohash to derivedHex
    }
    val myHex = derivedSelfIdentity?.takeIf { it.first == currentGeohash }?.second
    val peopleIncludingSelf = remember(geohashPeople, myHex, nickname) {
        val currentMyHex = myHex
        if (currentMyHex != null && geohashPeople.none { it.id.equals(currentMyHex, ignoreCase = true) }) {
            listOf(
                GeoPerson(
                    id = currentMyHex,
                    displayName = nickname.ifBlank { "anon" },
                    lastSeen = Date(0)
                )
            ) + geohashPeople
        } else {
            geohashPeople
        }
    }
    val visiblePeople = remember(peopleIncludingSelf, excludedIdentityAliases) {
        peopleIncludingSelf.filterNot { person ->
            val alias = "nostr_${person.id.take(16)}".lowercase()
            alias in excludedIdentityAliases
        }
    }
    val sections = remember(visiblePeople, myHex, isTeleported, teleportedGeo) {
        sectionGeohashPeople(
            people = visiblePeople,
            myId = myHex,
            selfIsTeleported = isTeleported,
            teleportedIds = teleportedGeo
        )
    }
    val displayedPeople = remember(sections) {
        sections.onLocation + sections.teleportedIn
    }
    val teleportedPersonIds = remember(sections.teleportedIn) {
        sections.teleportedIn.mapTo(mutableSetOf()) { it.id.lowercase(Locale.ROOT) }
    }
    val duplicateBaseNames = remember(displayedPeople) {
        duplicateGeohashBaseNames(displayedPeople)
    }

    Column(modifier = modifier) {
        NetworkGroupLabel(text = stringResource(R.string.people_count_title, displayedPeople.size))

        if (displayedPeople.isEmpty()) {
            NetworkCard() {
                EmptyState(
                    icon = Icons.Outlined.PersonSearch,
                    title = stringResource(R.string.nobody_around)
                )
            }
        } else {
            @Composable
            fun personRow(person: GeoPerson) {
                val isMe = myHex != null && person.id.equals(myHex, ignoreCase = true)
                val personIsTeleported = if (isMe) {
                    isTeleported
                } else {
                    person.id.lowercase(Locale.ROOT) in teleportedPersonIds
                }
                GeohashPersonItem(
                    person = person,
                    isMe = isMe,
                    hasUnreadDM = unreadPrivateMessages.contains("nostr_${person.id.take(16)}"),
                    isTeleported = personIsTeleported,
                    viewModel = viewModel,
                    showHashSuffix = canonicalNicknameBase(person.displayName) in duplicateBaseNames,
                    onTap = {
                        if (!isMe) {
                            viewModel.startGeohashDM(person.id)
                            onTapPerson()
                        }
                    }
                )
            }

            // On-location people lead under the section title. Teleported visitors get their own
            // label only when there is an on-location group above to separate them from; each
            // row's status line already says how the person arrived.
            if (sections.onLocation.isNotEmpty()) {
                PeopleCard(
                    people = sections.onLocation,
                    row = { personRow(it) }
                )
            }

            if (sections.teleportedIn.isNotEmpty()) {
                if (sections.onLocation.isNotEmpty()) {
                    NetworkGroupLabel(
                        text = stringResource(R.string.section_teleported_in).uppercase(),
                        top = 16.dp
                    )
                }
                PeopleCard(
                    people = sections.teleportedIn,
                    row = { personRow(it) }
                )
            }
        }
    }
}

internal data class GeohashPeopleSections(
    val onLocation: List<GeoPerson>,
    val teleportedIn: List<GeoPerson>
)

/**
 * Names that require a short identity suffix, calculated across both people sections.
 *
 * Matching is case-insensitive to mirror geohash chat's nickname collision handling.
 */
internal fun duplicateGeohashBaseNames(people: List<GeoPerson>): Set<String> =
    people
        .groupingBy { canonicalNicknameBase(it.displayName) }
        .eachCount()
        .filterValues { it > 1 }
        .keys

/**
 * The same `#abcd` disambiguator used by geohash chat.
 *
 * Presence rows normally carry only a base nickname, so derive the suffix from the full Nostr
 * public key when a collision exists. Announced suffixes cannot override that identity.
 */
internal fun geohashIdentitySuffix(person: GeoPerson, showHashSuffix: Boolean): String {
    if (!showHashSuffix) return ""
    return "#${person.id.takeLast(4)}"
}

internal fun disambiguatedGeohashDisplayName(
    person: GeoPerson,
    duplicateBaseNames: Set<String>,
): String {
    val baseName = splitSuffix(person.displayName.trim()).first
    val showSuffix = canonicalNicknameBase(baseName) in duplicateBaseNames
    return baseName + geohashIdentitySuffix(person, showSuffix)
}

/**
 * Split announced identities by how they entered this geohash. Bare `anon` heartbeat identities
 * are omitted, while announced names such as `anon1234` remain ordinary participants. Self is
 * retained even before a nickname announcement and is always first in the matching section.
 */
internal fun sectionGeohashPeople(
    people: List<GeoPerson>,
    myId: String?,
    selfIsTeleported: Boolean,
    teleportedIds: Set<String>
): GeohashPeopleSections {
    val normalizedMyId = myId?.lowercase(Locale.ROOT)
    val normalizedTeleportedIds = teleportedIds
        .mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }
    fun isSelf(person: GeoPerson): Boolean =
        normalizedMyId != null && person.id.lowercase(Locale.ROOT) == normalizedMyId
    fun isTeleported(person: GeoPerson): Boolean =
        if (isSelf(person)) selfIsTeleported
        else person.id.lowercase(Locale.ROOT) in normalizedTeleportedIds

    val displayedPeople = people.filter { person ->
        isSelf(person) || !isUnannouncedNickname(person.displayName)
    }
    val ordered = displayedPeople.sortedWith(
        compareByDescending<GeoPerson>(::isSelf)
            .thenByDescending { it.lastSeen }
    )
    return GeohashPeopleSections(
        onLocation = ordered.filterNot(::isTeleported),
        teleportedIn = ordered.filter(::isTeleported)
    )
}

/** One uncapped card of people. The enclosing sheet owns scrolling. */
@Composable
private fun PeopleCard(
    people: List<GeoPerson>,
    modifier: Modifier = Modifier,
    row: @Composable (GeoPerson) -> Unit
) {
    NetworkCard(modifier = modifier) {
        AnimatedRowColumn(items = people, key = { it.id }) { index, person ->
            Column {
                if (index > 0) GroupedDivider(startInset = NetworkRowDividerInset)
                row(person)
            }
        }
    }
}

@Composable
private fun GeohashPersonItem(
    person: GeoPerson,
    isMe: Boolean,
    hasUnreadDM: Boolean,
    isTeleported: Boolean,
    viewModel: ChatViewModel,
    showHashSuffix: Boolean,
    onTap: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    val colorScheme = MaterialTheme.colorScheme

    val statusIconRes =
        if (isTeleported) R.drawable.ic_spec_teleport
        else R.drawable.ic_spec_on_location_person
    val statusText = if (isTeleported) {
        stringResource(R.string.cd_teleported)
    } else {
        stringResource(R.string.section_on_location)
    }

    val (baseNameRaw, _) = splitSuffix(person.displayName)
    val baseName = truncateNickname(baseNameRaw)
    val suffix = geohashIdentitySuffix(person, showHashSuffix)
    val assignedColor = colorForPeer(
        viewModel.peerIdentityForNostrPubkey(person.id),
        palette
    )
    val baseColor = if (isMe) palette.accentOrange else assignedColor
    val unreadDescription = stringResource(R.string.cd_unread_message)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTap)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PeerAvatar(
            name = baseNameRaw,
            color = baseColor,
            badge = {
                Icon(
                    painter = painterResource(statusIconRes),
                    contentDescription = statusText,
                    modifier = Modifier.size(13.dp),
                    tint = if (isTeleported) palette.accentPurple else colorScheme.primary
                )
            }
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            NetworkPersonName(
                name = baseName,
                suffix = suffix,
                emphasized = isMe || hasUnreadDM,
                color = if (isMe) palette.accentOrange else colorScheme.onSurface,
                trailingLabel = if (isMe) stringResource(R.string.you_suffix) else null
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isTeleported) palette.accentPurple else colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }

        if (hasUnreadDM) {
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(10.dp)
                    .background(palette.accentOrange, CircleShape)
                    .semantics { contentDescription = unreadDescription }
            )
        }
    }
}
