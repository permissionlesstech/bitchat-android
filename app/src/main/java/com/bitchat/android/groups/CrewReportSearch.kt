package com.bitchat.android.groups

import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.util.ByteArrayWrapper
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Finds every report for a crew, new ones as they come and old ones page by page. A relay answers
 * with its newest events only, and many reports about some members must not hide the one about
 * whoever is lost.
 */
internal class CrewReportSearch(
    private val relays: Relays,
    private val maxAttemptedFingerprints: Int = MAX_ATTEMPTED_FINGERPRINTS
) {
    interface Relays {
        val urls: List<String>

        /**
         * Asks [url] for the reports up to [untilSeconds], or for all and those still to come. Calls
         * [onEvent] for each, then [onStored] once it has sent what it had. Returns how to end it.
         */
        fun subscribe(
            url: String,
            keys: Collection<String>,
            untilSeconds: Int?,
            onEvent: (NostrEvent) -> Unit,
            onStored: () -> Unit
        ): () -> Unit
    }

    private val seen = Collections.synchronizedSet(HashSet<String>())
    private val attemptedFingerprints = object : LinkedHashMap<ByteArrayWrapper, Unit>(
        INITIAL_ATTEMPTED_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<ByteArrayWrapper, Unit>?
        ): Boolean = size > maxAttemptedFingerprints
    }

    init {
        require(maxAttemptedFingerprints > 0) { "maxAttemptedFingerprints must be positive" }
    }

    fun isSeen(eventId: String): Boolean = eventId in seen

    fun markSeen(eventId: String): Boolean = seen.add(eventId)

    /**
     * Claims a one-time verification attempt for this exact [event] payload.
     *
     * Returns false when [event.id] is already accepted via [markSeen] or the exact same full
     * event fingerprint is already in the bounded LRU cache (refreshing its recency). A genuine
     * copy sharing [event.id] with an earlier forged copy hashes to a different fingerprint and
     * remains eligible until an authentic copy calls [markSeen].
     */
    fun claimAttempt(event: NostrEvent): Boolean {
        if (event.id in seen) return false
        val fingerprint = event.contentFingerprint()
        return synchronized(attemptedFingerprints) {
            attemptedFingerprints.put(fingerprint, Unit) == null
        }
    }

    /**
     * Hands unseen reports for [keys] to [onReport] until cancelled.
     *
     * Callers call [markSeen] only after authenticating the event off the relay socket thread so
     * forged or undecryptable copies cannot poison deduplication and suppress genuine copies.
     */
    suspend fun follow(keys: Collection<String>, onReport: (NostrEvent) -> Unit): Unit = coroutineScope {
        relays.urls.forEach { url ->
            launch {
                val newest = Page(onReport)
                val end = relays.subscribe(url, keys, untilSeconds = null, newest::add, newest::finish)
                try {
                    readOlder(url, keys, newest.oldest(), onReport)
                    awaitCancellation()
                } finally {
                    end()
                }
            }
        }
    }

    /** Goes back from [newestSeconds] until nothing older comes, for a relay may send few at a time. */
    private suspend fun readOlder(
        url: String,
        keys: Collection<String>,
        newestSeconds: Int?,
        onReport: (NostrEvent) -> Unit
    ) {
        var until = newestSeconds ?: return
        repeat(MAX_PAGES) {
            val page = Page(onReport)
            val end = relays.subscribe(url, keys, until, page::add, page::finish)
            // The second it starts with comes again, as the last page may have ended within it.
            val oldest = try {
                page.oldest()
            } finally {
                end()
            }
            if (oldest == null || oldest >= until) return
            until = oldest
        }
    }

    private inner class Page(private val onReport: (NostrEvent) -> Unit) {
        private val stored = CompletableDeferred<Int?>()
        private var oldest: Int? = null

        fun add(event: NostrEvent) {
            synchronized(this) { oldest = minOf(oldest ?: event.createdAt, event.createdAt) }
            if (event.id in seen) return
            onReport(event)
        }

        fun finish() {
            stored.complete(synchronized(this) { oldest })
        }

        /** When the oldest report was made, once the relay has sent all it had, or null for none. */
        suspend fun oldest(): Int? = stored.await()
    }

    companion object {
        /** Anyone near can make up reports for a key they heard, so this has to end. */
        const val MAX_PAGES = 40

        /** Caps full-event fingerprints retained to coalesce repeated unauthenticated copies. */
        const val MAX_ATTEMPTED_FINGERPRINTS = 4_096

        private const val INITIAL_ATTEMPTED_CAPACITY = 64
    }
}
