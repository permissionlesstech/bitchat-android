package com.bitchat.android.ui.people

import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.conversations.GeohashAliasRegistry
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.nostr.dm.AccountNostrConversations
import com.bitchat.android.nostr.geohash.GeohashConversationRegistry
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.wifiaware.WifiAwareController

/**
 * Who a private chat is with, as its header and its overview show them. Both draw the same avatar,
 * name and state, so both read it from here.
 */
@Immutable
internal data class ConversationPerson(
    val conversationID: String,
    /** Their id on the mesh right now, or null while they are not on it. */
    val meshPeerID: String?,
    /** Of their mesh identity, or null while we do not know it. */
    val fingerprint: String?,
    val name: String,
    /** [name], with the location channel in front for someone met in one. */
    val title: String,
    val identity: PeerIdentity,
    /** Any chat over Nostr: with an account, or with an identity from a location channel. */
    val isNostrPeer: Boolean,
    /** Someone from a location channel, under an identity made for it. */
    val isLocationContact: Boolean,
    /** Plain NIP-17 clients have no Noise key, so BitChat favorites cannot reach them. */
    val isStandardNostrContact: Boolean,
    /** Photos and voice notes reach everyone whose app is known to be BitChat, over any route. */
    val acceptsMedia: Boolean,
    val isConnected: Boolean,
    val isDirect: Boolean,
    val isWifiAware: Boolean,
    val isReachedOverNostr: Boolean,
    /** A mutual favorite whose Nostr key we know: Nostr carries the chat while the mesh cannot. */
    val hasNostrFallback: Boolean,
    val sessionState: String?,
    val isFavorite: Boolean,
    val theyFavoritedUs: Boolean,
    val isVerified: Boolean
) {
    val color: Color
        @Composable get() = colorForPeer(identity, LocalPaperPalette.current)

    /** How they are reached right now, in a few words. */
    val reachability: String
        @Composable get() = reachabilityDescription(
            isConnected = isConnected && !isReachedOverNostr,
            isReachableOverNostr = isReachedOverNostr,
            isWifiAware = isWifiAware,
            isDirect = isDirect
        )

    /** A mesh session does not matter while Nostr carries the chat. */
    val hasFailedSession: Boolean
        get() = !isReachedOverNostr && isFailedSession(sessionState)
}

@Composable
internal fun rememberConversationPerson(peerID: String, viewModel: ChatViewModel): ConversationPerson {
    val privateChats by viewModel.privateChats.collectAsStateWithLifecycle()
    val peerNicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val peerDirectMap by viewModel.peerDirect.collectAsStateWithLifecycle()
    val peerSessionStates by viewModel.peerSessionStates.collectAsStateWithLifecycle()
    val favoritePeers by viewModel.favoritePeers.collectAsStateWithLifecycle()
    val peerFavoritedUs by viewModel.peerFavoritedUs.collectAsStateWithLifecycle()
    val peerFingerprints by viewModel.peerFingerprints.collectAsStateWithLifecycle()
    val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()
    val wifiAwareConnected by WifiAwareController.connectedPeers.collectAsStateWithLifecycle()

    val isGroup = GroupIds.isGroup(peerID)
    val contact = remember(peerID, connectedPeers, favoritePeers) { ContactDirectory.resolve(peerID) }
    val meshPeerID = contact.meshPeerID
    val isNostrPeer = peerID.startsWith("nostr_") || peerID.startsWith("nostr:")
    // Account-mailbox Nostr DMs share the `nostr_` prefix with geohash DMs but must never be
    // titled or handled as a location persona.
    val accountNostrPubkey = remember(peerID) {
        if (isNostrPeer) AccountNostrConversations.pubkeyHex(peerID) else null
    }
    val favorite = remember(peerID, favoritePeers, peerFavoritedUs) {
        try {
            FavoritesPersistenceService.shared.getFavoriteStatus(peerID)
        } catch (_: Exception) {
            null
        }
    }
    val favoriteName = favorite?.peerNickname
        ?.takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }

    val isDirect = meshPeerID?.let { peerDirectMap[it] } == true || peerDirectMap[peerID] == true
    val isConnected = meshPeerID?.let { it in connectedPeers } == true || peerID in connectedPeers || isDirect
    val hasNostrFallback = favorite?.isMutual == true && favorite.peerNostrPublicKey != null
    val isReachedOverNostr = isNostrPeer || (!isConnected && hasNostrFallback)

    val isLocationContact = isNostrPeer && accountNostrPubkey == null
    val geohash = if (isLocationContact) GeohashConversationRegistry.get(peerID) ?: "geohash" else null
    val unknownName = stringResource(R.string.unknown)
    val name = remember(peerID, peerNicknames, contact, favoriteName, geohash, unknownName) {
        if (geohash != null) {
            GeohashAliasRegistry.get(peerID)?.takeIf(String::isNotEmpty)
                ?.let { viewModel.displayNameForGeohashConversation(it, geohash) }
                ?: peerNicknames[peerID]
                ?: unknownName
        } else {
            val known = contact.displayName ?: favoriteName
            val account = accountNostrPubkey?.let { known ?: AccountNostrConversations.shortNpub(it) }
            account
                ?: peerNicknames[peerID]
                ?: meshPeerID?.let { peerNicknames[it] }
                ?: known
                ?: viewModel.resolvePeerDisplayNameForFingerprint(peerID)
        }
    }

    val messageCount = (privateChats[contact.conversationID] ?: privateChats[peerID])?.size
    val isStandardNostrContact = remember(peerID, messageCount) {
        isNostrPeer && AccountNostrConversations.isStandardNip17Plaintext(peerID)
    }
    val acceptsMedia = remember(peerID, messageCount) {
        // Someone met in a location channel hides behind a throwaway identity: no media at all.
        !isNostrPeer || (!isLocationContact && AccountNostrConversations.usesBitchat(peerID))
    }
    val fingerprint = meshPeerID?.let { peerFingerprints[it] }
        ?: peerFingerprints[peerID]
        ?: ContactIdentityResolver.fingerprintFromContactConversationId(peerID)
    val isFavorite = remember(favoritePeers, fingerprint, peerID, favorite, isGroup) {
        !isGroup &&
            if (fingerprint != null) favoritePeers.contains(fingerprint) else viewModel.isFavorite(peerID)
    }
    val isVerified = remember(peerID, verifiedFingerprints) {
        viewModel.isPeerVerified(peerID, verifiedFingerprints)
    }

    return ConversationPerson(
        conversationID = if (isGroup) peerID else contact.conversationID,
        meshPeerID = meshPeerID,
        fingerprint = fingerprint,
        name = name,
        title = if (geohash != null) RtlBidiHelper.isolateLtr("#$geohash/@$name") else name,
        identity = (accountNostrPubkey ?: GeohashAliasRegistry.get(peerID)?.takeIf { isNostrPeer })
            ?.let(viewModel::peerIdentityForNostrPubkey)
            ?: viewModel.peerIdentityForMeshPeer(peerID),
        isNostrPeer = isNostrPeer,
        isLocationContact = isLocationContact,
        isStandardNostrContact = isStandardNostrContact,
        acceptsMedia = acceptsMedia,
        isConnected = isConnected,
        isDirect = isDirect,
        isWifiAware = meshPeerID in wifiAwareConnected.keys || peerID in wifiAwareConnected.keys,
        isReachedOverNostr = isReachedOverNostr,
        hasNostrFallback = hasNostrFallback,
        sessionState = resolveConversationSessionState(
            conversationID = peerID,
            activeMeshPeerID = meshPeerID,
            peerSessionStates = peerSessionStates
        ),
        isFavorite = isFavorite,
        theyFavoritedUs = (fingerprint != null && fingerprint in peerFavoritedUs) ||
            favorite?.theyFavoritedUs == true,
        isVerified = isVerified
    )
}

@Composable
internal fun ConversationPersonAvatar(
    person: ConversationPerson,
    modifier: Modifier = Modifier,
    size: Dp = PeerAvatarSize
) {
    val isReachable = person.isConnected || person.isReachedOverNostr
    PeerAvatar(
        name = person.name,
        color = person.color,
        modifier = modifier,
        size = size,
        isFavorite = person.isFavorite,
        theyFavoritedUs = person.theyFavoritedUs,
        isVerified = person.isVerified,
        isOffline = !isReachable,
        badge = if (!isReachable) null else {
            {
                ReachabilityBadge(
                    isConnected = !person.isReachedOverNostr,
                    isWifiAware = person.isWifiAware,
                    isDirect = person.isDirect
                )
            }
        }
    )
}
