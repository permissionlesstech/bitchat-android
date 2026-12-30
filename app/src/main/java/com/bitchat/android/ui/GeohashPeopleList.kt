package com.bitchat.android.ui

import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.component.paper.ArrangedItems
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.R
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import java.util.*

data class GeoPerson(
    val id: String,           // pubkey hex (lowercased) - matches iOS
    val displayName: String,  // nickname with #suffix - matches iOS
    val lastSeen: Date        // activity timestamp - matches iOS
)

/** The people of the selected location channel, ready to list. */
@Immutable
internal data class GeohashPeople(
    val sections: GeohashPeopleSections,
    val myPubkey: String?,
    val duplicateNames: Set<String>,
    val currentGeohash: String? = null
) {
    val count: Int get() = sections.onLocation.size + sections.teleportedIn.size

    fun filtered(matches: (GeoPerson) -> Boolean): GeohashPeople = copy(
        sections = GeohashPeopleSections(
            onLocation = sections.onLocation.filter(matches),
            teleportedIn = sections.teleportedIn.filter(matches)
        )
    )
}

/** Leaves out people with a conversation, whose identities are in [excludedIdentityAliases]. */
@Composable
internal fun rememberGeohashPeople(
    viewModel: ChatViewModel,
    excludedIdentityAliases: Set<String>
): GeohashPeople {
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val selectedLocationChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val isTeleported by viewModel.isTeleported.collectAsStateWithLifecycle()
    val teleportedGeo by viewModel.teleportedGeo.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()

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
    val visiblePeople = remember(peopleIncludingSelf, excludedIdentityAliases, currentGeohash) {
        peopleIncludingSelf.filterNot { person ->
            val geoConvId = currentGeohash?.let {
                com.bitchat.android.services.ContactIdentityResolver.geohashDmConversationId(it, person.id)
            }
            geoConvId != null && geoConvId in excludedIdentityAliases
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
    return remember(sections, myHex, currentGeohash) {
        GeohashPeople(
            sections = sections,
            myPubkey = myHex,
            duplicateNames = duplicateGeohashBaseNames(sections.onLocation + sections.teleportedIn),
            currentGeohash = currentGeohash
        )
    }
}

/** People who are here, then those who teleported in, each as one card. */
internal fun LazyListScope.geohashPeopleItems(
    people: GeohashPeople,
    arranged: ArrangedItems<*>,
    viewModel: ChatViewModel,
    onOpen: (GeoPerson) -> Unit
) {
    fun section(@StringRes title: Int, members: List<GeoPerson>, isTeleported: Boolean) {
        if (members.isEmpty()) return
        item(key = "geohash_label:$title", contentType = "label") {
            val palette = LocalPaperPalette.current
            NetworkSectionLabel(
                text = stringResource(title),
                modifier = itemMotion(arranged),
                count = members.size,
                dotColor = if (isTeleported) palette.accentPurple else palette.accentGreen
            )
        }
        itemsIndexed(
            items = members,
            key = { _, person -> "geohash:${person.id}" },
            contentType = { _, _ -> "person" }
        ) { index, person ->
            val isMe = person.id.equals(people.myPubkey, ignoreCase = true)
            NetworkCardRow(
                isFirst = index == 0,
                isLast = index == members.lastIndex,
                modifier = itemMotion(arranged)
            ) {
                GeohashPersonRow(
                    person = person,
                    isMe = isMe,
                    isTeleported = isTeleported,
                    showHashSuffix = canonicalNicknameBase(person.displayName) in people.duplicateNames,
                    currentGeohash = people.currentGeohash,
                    viewModel = viewModel,
                    onClick = if (isMe) null else ({ onOpen(person) })
                )
            }
        }
    }
    section(R.string.section_on_location, people.sections.onLocation, isTeleported = false)
    section(R.string.section_teleported_in, people.sections.teleportedIn, isTeleported = true)
}

@Immutable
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

@Composable
private fun GeohashPersonRow(
    person: GeoPerson,
    isMe: Boolean,
    isTeleported: Boolean,
    showHashSuffix: Boolean,
    currentGeohash: String?,
    viewModel: ChatViewModel,
    onClick: (() -> Unit)?
) {
    val palette = LocalPaperPalette.current
    val name = splitSuffix(person.displayName).first
    // The identity hue lives on the avatar; the name stays ink so it reads first. Orange is self.
    val color = if (isMe) palette.accentOrange
    else colorForPeer(viewModel.peerIdentityForNostrPubkey(person.id), palette)
    val draftConversationID = if (isMe) null else {
        currentGeohash?.let {
            com.bitchat.android.services.ContactIdentityResolver.geohashDmConversationId(it, person.id)
        }
    }
    val draft = if (draftConversationID == null) "" else {
        rememberConversationDraft(viewModel, draftConversationID)
    }
    NetworkRow(
        avatar = {
            PeerAvatar(
                name = name,
                color = color,
                badge = {
                    Icon(
                        painter = painterResource(
                            if (isTeleported) R.drawable.ic_spec_teleport
                            else R.drawable.ic_spec_on_location_person
                        ),
                        contentDescription = stringResource(
                            if (isTeleported) R.string.cd_teleported
                            else R.string.section_on_location
                        ),
                        modifier = Modifier.size(12.dp),
                        tint = if (isTeleported) palette.accentPurple else palette.accentGreen
                    )
                }
            )
        },
        onClick = onClick,
        details = if (draft.isEmpty()) null else ({ DraftPreview(draft) })
    ) {
        NetworkName(
            name = truncateNickname(name),
            suffix = if (isMe) stringResource(R.string.you_suffix)
            else geohashIdentitySuffix(person, showHashSuffix),
            suffixStyle = if (isMe) MaterialTheme.typography.bodyMedium else PaperType.monoValue,
            isEmphasized = isMe,
            color = if (isMe) palette.accentOrange else palette.ink
        )
    }
}
