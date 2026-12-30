package com.bitchat.android.ui.people

import com.bitchat.android.bridge.BridgedParticipant
import com.bitchat.android.chat.ConversationSummary

internal enum class NetworkNoticeKind { LOADING, ERROR, NO_RESULTS, EMPTY }

/** What [MeshPeerListSheet] lists. */
internal data class MeshPeerListContent(
    /** False while some of the lists are still empty only because they are being read. */
    val isLoaded: Boolean,
    val hasNearbyCard: Boolean,
    val notice: NetworkNoticeKind?,
    val entries: MeshPeerListEntries
) {
    /**
     * Where the crowd begins: the heading above everyone we have neither a conversation with nor
     * marked as a favorite. Null while nobody else is there, or while that is not known yet.
     */
    fun peopleIndex(): Int? {
        if (!isLoaded || !entries.hasCrowd) return null
        val search = 1
        val nearbyCard = if (hasNearbyCard) 1 else 0
        val noticeRow = if (notice != null) 1 else 0
        val channelRows = if (entries.channels.isEmpty()) 0 else entries.channels.size + 1
        return search + nearbyCard + noticeRow + entries.conversations.size + entries.favorites.size + channelRows
    }

    /** Which items there are and in what order, whatever they show. */
    fun arrangement(): List<Any?> = buildList {
        add(hasNearbyCard)
        add(notice)
        add(entries.conversations.map { it.conversationID })
        add(entries.favorites.map { it.peerID })
        add(entries.channels)
        add(entries.geohashPeople?.sections?.onLocation?.map { it.id })
        add(entries.geohashPeople?.sections?.teleportedIn?.map { it.id })
        add(entries.others.map { it.peerID })
        add(entries.bridgedPeople.map { it.pubkey })
    }
}

/** Everyone and everything the people list has to show, section by section. */
internal data class MeshPeerListEntries(
    val conversations: List<ConversationSummary>,
    val favorites: List<NetworkPerson>,
    val channels: List<String>,
    /** The people of the selected location channel, or null on the mesh. */
    val geohashPeople: GeohashPeople?,
    /** The people in range, or none in a location channel. */
    val others: List<NetworkPerson>,
    val bridgedPeople: List<BridgedParticipant>
) {
    val count: Int
        get() = conversations.size + favorites.size + channels.size + others.size +
            bridgedPeople.size + (geohashPeople?.count ?: 0)

    /** Whether there is anyone we have neither a conversation with nor marked as a favorite. */
    val hasCrowd: Boolean
        get() = others.isNotEmpty() || bridgedPeople.isNotEmpty() ||
            geohashPeople?.sections?.let { it.onLocation.isNotEmpty() || it.teleportedIn.isNotEmpty() } == true

    /** Only the entries that contain [search], or all of them while it is empty. */
    fun matching(search: String): MeshPeerListEntries {
        fun matches(vararg texts: String?) =
            search.isEmpty() || texts.any { it?.contains(search, ignoreCase = true) == true }
        return MeshPeerListEntries(
            conversations = conversations.filter {
                matches(it.displayName, it.latestMessagePreview, it.latestSenderName, it.draft)
            },
            favorites = favorites.filter { matches(it.displayName) },
            channels = channels.filter { matches(it) },
            geohashPeople = geohashPeople?.filtered { matches(it.displayName) },
            others = others.filter { matches(it.displayName) },
            bridgedPeople = bridgedPeople.filter { matches(it.displayName) }
        )
    }
}
