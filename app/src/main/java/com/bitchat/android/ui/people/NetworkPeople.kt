package com.bitchat.android.ui.people

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.chat.canonicalNicknameBase
import com.bitchat.android.chat.meshIdentitySuffix
import com.bitchat.android.chat.unknownPersonLabel
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.util.hexEncodedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Someone in the network sheet we have no conversation with yet. */
@Immutable
internal data class NetworkPerson(
    /** Live mesh peer ID, or the Noise key of a favorite who is out of range. */
    val peerID: String,
    val displayName: String,
    val isConnected: Boolean,
    val isFavorite: Boolean = false,
    val theyFavoritedUs: Boolean = false,
    val isVerified: Boolean = false,
    val isDirect: Boolean = false,
    val isWifiAware: Boolean = false,
    /** Out of range, but reachable over Nostr. */
    val isReachableOverNostr: Boolean = false,
    /** Tells people with the same nickname apart. Empty while the nickname is unique. */
    val suffix: String = ""
)

/** [favorites] belong with the conversations; [others] can be a whole crowd and come last. */
@Immutable
internal data class NetworkPeople(
    val favorites: List<NetworkPerson>,
    val others: List<NetworkPerson>
)

/** Orders people for the network sheet and marks nicknames that more than one of them uses. */
internal fun arrangeNetworkPeople(people: List<NetworkPerson>): NetworkPeople {
    val nameCounts = people.groupingBy { canonicalNicknameBase(it.displayName) }.eachCount()
    val (favorites, others) = people
        .map { person ->
            val isShared = (nameCounts[canonicalNicknameBase(person.displayName)] ?: 0) > 1
            person.copy(suffix = meshIdentitySuffix(person.peerID, person.displayName, isShared))
        }
        .sortedWith(compareBy({ it.displayName.lowercase() }, { it.peerID }))
        .partition { it.isFavorite }
    return NetworkPeople(favorites.sortedByDescending { it.isConnected }, others)
}

/**
 * Connected peers and all favorites, without those who already have a conversation, whose
 * identities are in [conversationAliases]. Null until first worked out.
 */
@Composable
internal fun rememberNetworkPeople(
    viewModel: ChatViewModel,
    conversationAliases: Set<String>
): NetworkPeople? {
    val context = LocalContext.current
    val identityStateManager = remember(context) {
        SecureIdentityStateManager(context.applicationContext)
    }
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val nicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val favoritePeers by viewModel.favoritePeers.collectAsStateWithLifecycle()
    val peerFavoritedUs by viewModel.peerFavoritedUs.collectAsStateWithLifecycle()
    val fingerprints by viewModel.peerFingerprints.collectAsStateWithLifecycle()
    val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()
    val sessionStates by viewModel.peerSessionStates.collectAsStateWithLifecycle()
    val directPeers by viewModel.peerDirect.collectAsStateWithLifecycle()
    val wifiAwarePeers by com.bitchat.android.wifiaware.WifiAwareController.connectedPeers
        .collectAsStateWithLifecycle()

    val people by produceState<NetworkPeople?>(
        initialValue = null,
        conversationAliases, connectedPeers, nicknames, favoritePeers, peerFavoritedUs,
        fingerprints, verifiedFingerprints, sessionStates, directPeers, wifiAwarePeers
    ) {
        // Resolving everyone's identity takes too long for the main thread in a large mesh. Set
        // from within, so that a mesh that keeps changing still gets to show each result.
        withContext(peopleDispatcher) {
            value = collectNetworkPeople(
                viewModel = viewModel,
                identityStateManager = identityStateManager,
                conversationAliases = conversationAliases,
                connectedPeers = connectedPeers.filter { it != viewModel.myPeerID },
                nicknames = nicknames,
                favoritePeers = favoritePeers,
                peerFavoritedUs = peerFavoritedUs,
                fingerprints = fingerprints,
                verifiedFingerprints = verifiedFingerprints,
                directPeers = directPeers,
                wifiAwarePeerIDs = wifiAwarePeers.keys,
                unnamedLabel = unknownPersonLabel(context)
            )
        }
    }
    return people
}

/** One at a time, so that an older result cannot replace a newer one. */
private val peopleDispatcher = Dispatchers.Default.limitedParallelism(1)

private fun collectNetworkPeople(
    viewModel: ChatViewModel,
    identityStateManager: SecureIdentityStateManager,
    conversationAliases: Set<String>,
    connectedPeers: List<String>,
    nicknames: Map<String, String>,
    favoritePeers: Set<String>,
    peerFavoritedUs: Set<String>,
    fingerprints: Map<String, String>,
    verifiedFingerprints: Set<String>,
    directPeers: Map<String, Boolean>,
    wifiAwarePeerIDs: Set<String>,
    /** Stands in for a name we have not heard yet, instead of a raw ID. */
    unnamedLabel: String
): NetworkPeople {
    val ourFavorites = runCatching { FavoritesPersistenceService.shared.getOurFavorites() }
        .getOrDefault(emptyList())
    // Includes people with a conversation, so that no favorite shows up twice.
    val connectedKeys = HashSet<String>()

    val connected = connectedPeers.mapNotNull { peerID ->
        val info = runCatching { viewModel.getMeshPeerInfo(peerID) }.getOrNull()
        val noiseHex = info?.noisePublicKey?.hexEncodedString()
            ?: runCatching { identityStateManager.getCachedNoiseKey(peerID) }.getOrNull()
        val nostrHex = runCatching {
            FavoritesPersistenceService.shared.findNostrPubkeyForPeerID(peerID)
                ?.let(ContactIdentityResolver::nostrPubkeyHex)
        }.getOrNull()
        noiseHex?.let { connectedKeys += it.lowercase() }
        nostrHex?.let { connectedKeys += it.lowercase() }

        val aliases = runCatching { ContactDirectory.aliasesForConversation(peerID) }
            .getOrDefault(setOf(peerID))
        if (aliases.any { it.lowercase() in conversationAliases }) return@mapNotNull null

        val fingerprint = fingerprints[peerID]
        NetworkPerson(
            peerID = peerID,
            displayName = nicknames[peerID] ?: unnamedLabel,
            isConnected = true,
            isFavorite = if (fingerprint != null) fingerprint in favoritePeers
            else viewModel.isFavorite(peerID),
            theyFavoritedUs = (fingerprint != null && fingerprint in peerFavoritedUs) ||
                runCatching {
                    FavoritesPersistenceService.shared.getFavoriteStatus(peerID)
                        ?.theyFavoritedUs == true
                }.getOrDefault(false),
            isVerified = viewModel.isPeerVerified(peerID, verifiedFingerprints),
            isDirect = directPeers[peerID] ?: (info?.isDirectConnection == true),
            isWifiAware = peerID in wifiAwarePeerIDs
        )
    }

    val outOfRange = ourFavorites.mapNotNull { favorite ->
        val noiseHex = ContactIdentityResolver.noiseKeyHex(favorite.peerNoisePublicKey)
        val nostrHex = favorite.peerNostrPublicKey?.let(ContactIdentityResolver::nostrPubkeyHex)
        val isConnected = listOfNotNull(noiseHex, nostrHex).any { it.lowercase() in connectedKeys }
        if (isConnected || noiseHex.lowercase() in conversationAliases) return@mapNotNull null
        NetworkPerson(
            peerID = noiseHex,
            displayName = nicknames[noiseHex] ?: favorite.peerNickname,
            isConnected = false,
            isFavorite = true,
            theyFavoritedUs = favorite.theyFavoritedUs,
            isVerified = viewModel.isNoisePublicKeyVerified(
                favorite.peerNoisePublicKey, verifiedFingerprints
            ),
            isReachableOverNostr = favorite.isMutual && favorite.peerNostrPublicKey != null
        )
    }
    return arrangeNetworkPeople(connected + outOfRange)
}
