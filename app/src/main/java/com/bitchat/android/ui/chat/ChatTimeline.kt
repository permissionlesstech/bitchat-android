package com.bitchat.android.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.chat.GeoPerson
import com.bitchat.android.chat.disambiguatedGeohashDisplayName
import com.bitchat.android.chat.disambiguatedMeshDisplayName
import com.bitchat.android.chat.duplicateGeohashBaseNames
import com.bitchat.android.chat.duplicateMeshBaseNames
import com.bitchat.android.chat.isUnannouncedNickname
import com.bitchat.android.model.PeerIdentity

/** Which timeline of the public chat is on screen: a `#channel`, or else a location or the mesh. */
internal data class ChatTimeline(
    val channel: String?,
    val location: ChannelID?,
) {
    /** The open location channel, unless a `#channel` covers it. */
    private val openLocation = (location as? ChannelID.Location).takeIf { channel == null }

    val isLocation: Boolean get() = openLocation != null
    val isMesh: Boolean get() = channel == null && openLocation == null

    /**
     * Drives the per-conversation scroll position and animation state in MessagesList. Goes with
     * [messages]: a different timeline always has a different key.
     */
    val key: String = when {
        channel != null -> "channel:$channel"
        openLocation != null -> "geo:${openLocation.channel.geohash}"
        else -> "mesh"
    }

    fun messages(
        mesh: List<BitchatMessage>,
        channelMessages: Map<String, List<BitchatMessage>>,
    ): List<BitchatMessage> = when {
        channel != null -> channelMessages[channel] ?: emptyList()
        openLocation != null -> channelMessages["geo:${openLocation.channel.geohash}"] ?: emptyList()
        else -> mesh
    }
}

/** The people who can be mentioned in [timeline] without having written anything there yet. */
@Composable
internal fun rememberKnownMentionPeers(
    timeline: ChatTimeline,
    connectedPeers: List<String>,
    peerNicknames: Map<String, String>,
    geohashPeople: List<GeoPerson>,
): List<Pair<String, PeerIdentity>> = remember(
    timeline,
    connectedPeers,
    peerNicknames,
    geohashPeople,
) {
    if (timeline.isLocation) {
        val duplicateNames = duplicateGeohashBaseNames(geohashPeople)
        geohashPeople.mapNotNull { person ->
            if (isUnannouncedNickname(person.displayName)) return@mapNotNull null
            val displayName = disambiguatedGeohashDisplayName(person, duplicateNames)
            displayName to PeerIdentity.nostr(person.id)
        }
    } else {
        val duplicateNames = duplicateMeshBaseNames(peerNicknames)
        connectedPeers.mapNotNull { peerID ->
            peerNicknames[peerID]?.let { displayName ->
                disambiguatedMeshDisplayName(peerID, displayName, duplicateNames) to
                    PeerIdentity.mesh(peerID)
            }
        }
    }
}
