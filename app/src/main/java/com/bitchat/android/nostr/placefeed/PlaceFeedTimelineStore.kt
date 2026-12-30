package com.bitchat.android.nostr.placefeed

import com.bitchat.android.nostr.protocol.NostrEvent

/** Everything loaded for the open place, and which of it is ours. */
internal class PlaceFeedTimelineStore {
    val ownKeys = PlaceFeedOwnKeys()
    val notes = PlaceFeedNoteStore()
    val reactions = PlaceFeedReactionStore(notes, ownKeys)
    val deletions = PlaceFeedDeletionStore()

    /** Adds the top-level [post] that [event] carries, making room for it if needed. */
    fun insertPost(event: NostrEvent, post: PlaceFeedPost) {
        notes.insertPost(event, post)
        reactions.dropTargets(notes.evictOverflow())
    }

    /** Empties the timeline. Deletions and our keys stay. */
    fun clear() {
        notes.clear()
        reactions.clear()
    }
}
