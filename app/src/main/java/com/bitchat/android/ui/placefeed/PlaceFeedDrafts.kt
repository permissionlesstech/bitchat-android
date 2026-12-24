package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitchat.android.nostr.NostrProtocol
import com.bitchat.android.nostr.placefeed.PlaceFeedPreferences
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.nostr.placefeed.PostingIdentityMode

/**
 * What is typed for one post or reply but not sent yet. Identity and expiry start from the
 * defaults in Place Feed settings and can be overridden per post.
 */
@Stable
internal class PlaceFeedDraft {
    var text by mutableStateOf("")
    var identityMode by mutableStateOf(PlaceFeedPreferences.postingIdentityMode.value)
    var expiry by mutableStateOf(PlaceFeedPreferences.defaultExpiry.value)
    val attachments = mutableStateListOf<NostrProtocol.MediaAttachment>()
    var isUploading by mutableStateOf(false)
    var uploadError by mutableStateOf<String?>(null)

    /**
     * Thread drafts only: id of the reply being answered, or null to answer the thread's root.
     * Kept with the text so it comes back with it; resolved against the thread's current replies
     * when shown or sent, so a reply that was deleted or hidden falls back to the root.
     */
    var replyTargetId by mutableStateOf<String?>(null)

    val canSend: Boolean
        get() = text.isNotBlank() && !isUploading

    val isEmpty: Boolean
        get() = text.isEmpty() && attachments.isEmpty() && !isUploading && uploadError == null

    fun clear() {
        text = ""
        attachments.clear()
        uploadError = null
        replyTargetId = null
    }

    /**
     * For the end of a send that starts now. The page may be left, and come back to, while the post
     * is on its way: newer text and photos stay.
     */
    fun clearOnceSent(): (Boolean) -> Unit {
        val sentText = text
        val sentAttachments = attachments.toList()
        return { isSent ->
            if (isSent && text == sentText && attachments.toList() == sentAttachments && !isUploading) clear()
        }
    }

    /** An untouched draft follows the defaults; one with words in it keeps what was chosen for it. */
    fun applyDefaultsIfEmpty() {
        if (!isEmpty) return
        clear()
        identityMode = PlaceFeedPreferences.postingIdentityMode.value
        expiry = PlaceFeedPreferences.defaultExpiry.value
    }
}

/** The drafts of one place: the one for a new post plus a reply draft per thread root. */
internal class PlaceFeedDrafts {
    val feed = PlaceFeedDraft()

    private val threads = lruMap<String, PlaceFeedDraft>(MAX_THREAD_DRAFTS)

    fun thread(rootId: String): PlaceFeedDraft = threads.getOrPut(rootId.lowercase(), ::PlaceFeedDraft)

    fun applyDefaultsIfEmpty() {
        feed.applyDefaultsIfEmpty()
        threads.values.forEach(PlaceFeedDraft::applyDefaultsIfEmpty)
    }

    fun clear() {
        feed.clear()
        threads.values.forEach(PlaceFeedDraft::clear)
        threads.clear()
    }

    companion object {
        const val MAX_THREAD_DRAFTS = 20
    }
}

/**
 * The drafts of every place, so that going back, or to another place, never throws away what was
 * typed or the photos already uploaded for it. Each place keeps its own: a post written for one
 * never shows up in another.
 *
 * In memory only, like the feed itself. A panic wipe clears it. Main thread only.
 */
internal object PlaceFeedDraftStore {
    private const val MAX_PLACES = 20
    private val places = lruMap<String, PlaceFeedDrafts>(MAX_PLACES)

    fun of(place: PlaceFeedTarget): PlaceFeedDrafts =
        places.getOrPut(keyOf(place), ::PlaceFeedDrafts).apply { applyDefaultsIfEmpty() }

    fun clear() {
        places.values.forEach(PlaceFeedDrafts::clear)
        places.clear()
    }

    /**
     * "Where I am" is one place, whichever cell that is. Otherwise a fix a few metres off would
     * lose the text, and the cells someone walked through would pile up here.
     */
    private fun keyOf(place: PlaceFeedTarget): String =
        if (place.isLiveDerived) "here:${place.geohash.length}" else place.geohash.lowercase()
}

private fun <K, V> lruMap(maxSize: Int) = object : LinkedHashMap<K, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxSize
}
