package com.bitchat.android.ui.people

import com.bitchat.android.bridge.BridgedParticipant
import com.bitchat.android.chat.ConversationSummary
import com.bitchat.android.ui.geohash.GeohashPeople

/** Everyone and everything the people list has to show, section by section. */
internal class MeshPeerListEntries(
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
