package com.bitchat.android.ui

import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.colorForPeer
import java.util.*

/**
 * Geohash people list — card groups matching location / settings sheet rows.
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

    PeerSheetSection(
        title = stringResource(R.string.people),
        count = displayedPeople.size,
        modifier = modifier
    ) {
        if (displayedPeople.isEmpty()) {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                PaperEmptyState(
                    icon = ImageVector.vectorResource(R.drawable.ic_spec_on_location_person),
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

            if (sections.onLocation.isNotEmpty()) {
                PeerSubgroupLabel(
                    text = stringResource(R.string.section_on_location),
                    dotColor = palette.accentGreen
                )
                PeopleCard(
                    people = sections.onLocation,
                    row = { personRow(it) }
                )
            }

            if (sections.teleportedIn.isNotEmpty()) {
                if (sections.onLocation.isNotEmpty()) Spacer(Modifier.size(14.dp))
                PeerSubgroupLabel(
                    text = stringResource(R.string.section_teleported_in),
                    dotColor = palette.accentPurple
                )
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


/** One card of people. Long lists scroll inside the card; the enclosing sheet owns the rest. */
@Composable
private fun PeopleCard(
    people: List<GeoPerson>,
    row: @Composable (GeoPerson) -> Unit
) {
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        AnimatedRowColumn(items = people, key = { it.id }) { index, person ->
            Column {
                if (index > 0) PaperDivider(startInset = PeerRowDividerInset)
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

    val statusIconRes =
        if (isTeleported) R.drawable.ic_spec_teleport
        else R.drawable.ic_spec_on_location_person

    val (baseNameRaw, _) = splitSuffix(person.displayName)
    val baseName = truncateNickname(baseNameRaw)
    val suffix = geohashIdentitySuffix(person, showHashSuffix)
    val assignedColor = colorForPeer(
        viewModel.peerIdentityForNostrPubkey(person.id),
        palette
    )
    // The identity hue lives on the avatar; the name stays ink so it reads first. Orange is self.
    val avatarColor = if (isMe) palette.accentOrange else assignedColor

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = PeerRowMinHeight)
            .clickable(onClick = onTap)
            .padding(horizontal = PaperSpacing.Card, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PeerAvatar(
            name = baseNameRaw,
            color = avatarColor,
            badge = {
                Icon(
                    painter = painterResource(statusIconRes),
                    contentDescription = if (isTeleported) {
                        stringResource(R.string.cd_teleported)
                    } else {
                        stringResource(R.string.section_on_location)
                    },
                    modifier = Modifier.size(12.dp),
                    tint = if (isTeleported) palette.accentPurple else palette.accentGreen
                )
            }
        )

        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = baseName,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (isMe || hasUnreadDM) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = if (isMe) palette.accentOrange else palette.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )

            if (suffix.isNotEmpty()) {
                Text(
                    text = suffix,
                    style = PaperType.monoValue,
                    color = palette.inkFaint,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 2.dp)
                )
            }

            if (isMe) {
                Text(
                    text = stringResource(R.string.you_suffix),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkMuted,
                    maxLines = 1
                )
            }
        }

        if (hasUnreadDM) {
            Icon(
                imageVector = Icons.Filled.Email,
                contentDescription = stringResource(R.string.cd_unread_message),
                modifier = Modifier.size(18.dp),
                tint = palette.accentOrange
            )
        }
    }
}
