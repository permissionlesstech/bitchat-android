package com.bitchat.android.ui.notices

import android.util.Log
import com.bitchat.android.identity.SecureIdentityStateManager
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.annotations.SerializedName
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * What this phone remembers about notices: which were seen or hidden, and who wrote them. Kept in
 * the encrypted store and erased with it by a panic wipe. Writes to disk, so not for the main thread.
 */
@ActivityRetainedScoped
class NoticeMemory internal constructor(
    private val load: () -> String?,
    private val save: (String) -> Unit,
    private val clockMs: () -> Long
) {
    @Inject
    constructor(identity: SecureIdentityStateManager) : this(
        load = { identity.getSecureValue(KEY) },
        save = { identity.storeSecureValue(KEY, it) },
        clockMs = System::currentTimeMillis
    )

    data class Contents(
        /** Notice ID to when the notice expires, and can be forgotten. */
        @SerializedName("seen") val seen: Map<String, Long> = emptyMap(),
        @SerializedName("hidden") val hidden: Map<String, Long> = emptyMap(),
        /** Signing key to fingerprint. Still tells who wrote a notice once they are out of range. */
        @SerializedName("authors") val authors: Map<String, String> = emptyMap()
    )

    private val _contents by lazy { MutableStateFlow(read()) }
    val contents: StateFlow<Contents> get() = _contents.asStateFlow()

    fun markSeen(notices: Collection<Notice>) = update { it.copy(seen = it.seen + notices.expiries()) }

    fun hide(notice: Notice) = update { it.copy(hidden = it.hidden + listOf(notice).expiries()) }

    fun rememberAuthors(found: Map<String, String>) = update { contents ->
        val authors = (contents.authors - found.keys) + found
        // The order alone is no reason to write.
        if (authors == contents.authors) contents
        else contents.copy(authors = authors.entries.toList().takeLast(MAX_AUTHORS).associate { it.toPair() })
    }

    @Synchronized
    private fun update(change: (Contents) -> Contents) {
        val old = _contents.value
        val changed = change(old)
        if (changed == old) return
        val now = clockMs()
        val new = changed.copy(
            seen = changed.seen.filterValues { it > now },
            hidden = changed.hidden.filterValues { it > now }
        )
        save(gson.toJson(new))
        _contents.value = new
    }

    private fun read(): Contents = try {
        // Gson leaves out the defaults, so a field that is missing is null whatever its type says.
        val saved = load()?.let { gson.fromJson(it, Saved::class.java) }
        Contents(saved?.seen.orEmpty(), saved?.hidden.orEmpty(), saved?.authors.orEmpty())
    } catch (_: JsonParseException) {
        Log.w(TAG, "Unreadable, starting over")
        Contents()
    }

    private class Saved(
        @SerializedName("seen") val seen: Map<String, Long>?,
        @SerializedName("hidden") val hidden: Map<String, Long>?,
        @SerializedName("authors") val authors: Map<String, String>?
    )

    private companion object {
        const val TAG = "NoticeMemory"
        const val KEY = "mesh_notices_v1"
        /** More than can have a notice at the same time. */
        const val MAX_AUTHORS = 500
        val gson = Gson()

        fun Collection<Notice>.expiries(): Map<String, Long> =
            associate { it.id to it.post.expiresAtMs.toLong() }
    }
}
