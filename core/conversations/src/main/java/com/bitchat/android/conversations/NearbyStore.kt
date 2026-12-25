package com.bitchat.android.conversations

import android.util.Log
import com.bitchat.android.model.BitchatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * The public mesh chat as [ConversationRepository] stores it: queues every change of [history] on
 * the writer thread, which [scope] runs on, and deletes the files a change gave up.
 */
class NearbyStore internal constructor(
    private val scope: CoroutineScope,
    /** Exists while something the user removed from the public chat may still be stored. */
    private val unfinishedRemoval: File,
    private val now: () -> Long,
    private val history: NearbyHistory,
    private val deleteStoredMedia: (Collection<String>) -> Unit
) {
    private companion object {
        // The name its log lines had before the public chat was stored by a class of its own.
        const val TAG = "ConversationRepository"
        const val EXPIRY_CHECK_MS = 15 * 60 * 1000L
    }

    private var retentionJob: Job? = null
    private var isComplete = false

    /** Reads the stored public chat. Always calls [onLoaded], with nothing if it cannot be read. */
    fun load(onLoaded: (NearbySnapshot) -> Unit) {
        scope.launch {
            var snapshot = NearbySnapshot(emptyList(), emptySet(), isComplete = false)
            change("load") {
                if (unfinishedRemoval.exists()) {
                    deleteStoredMedia(history.clear(emptySet(), now()).orphanedMediaPaths)
                    unfinishedRemoval.delete()
                }
                val (loaded, change) = history.load(now())
                snapshot = loaded
                change
            }
            isComplete = snapshot.isComplete
            onLoaded(snapshot)
            keepRetention()
        }
    }

    /** Keeps the place in the order of arrival for a stream that is stored once it ended. */
    fun reserve(messageID: String) {
        scope.launch {
            change("reserve") {
                history.reserve(messageID)
                NearbyChange()
            }
        }
    }

    /** [onEvicted] names messages whose files had to go to make room for this one. */
    fun record(message: BitchatMessage, onEvicted: (Set<String>) -> Unit) {
        scope.launch {
            val change = change("save") { history.record(message, now()) }
            change?.evictedMessageIDs?.takeIf { it.isNotEmpty() }?.let(onEvicted)
        }
    }

    /** Removes messages and their files. [forgottenKeys] stay hidden if a peer sends them again. */
    fun forget(messageIDs: Set<String>, forgottenKeys: Set<String> = emptySet()) {
        scope.launch { remove { history.forget(messageIDs, forgottenKeys, now()) } }
    }

    fun clear(forgottenKeys: Set<String>) {
        scope.launch { remove { history.clear(forgottenKeys, now()) } }
    }

    /**
     * Hands the messages of the sync archive to [onImported] that the history takes over. While
     * the history cannot be read, that is all of them, so that at least they are shown.
     */
    fun importArchived(messages: List<BitchatMessage>, onImported: (List<BitchatMessage>) -> Unit) {
        scope.launch {
            var imported = if (isComplete) emptyList() else messages
            if (isComplete) change("import") {
                imported = history.importArchived(messages, now())
                NearbyChange()
            }
            if (imported.isNotEmpty()) onImported(imported)
        }
    }

    /** Deletes the file of a message that was not let in, unless a stored one uses it as well. */
    fun deleteUnusedMedia(message: BitchatMessage) {
        scope.launch { change("clean up") { history.unusedMedia(message) } }
    }

    /** A wipe of the whole database took what was to be removed with it. */
    internal fun onWiped() {
        unfinishedRemoval.delete()
    }

    internal fun stopRetention() {
        retentionJob?.cancel()
    }

    /** What the user removed must not return, so if it cannot be deleted the next start clears all. */
    private inline fun remove(block: () -> NearbyChange) {
        if (change("remove", block) == null) {
            runCatching { unfinishedRemoval.createNewFile() }
                .onFailure { Log.e(TAG, "Unable to note a removal: ${it.message}") }
        }
    }

    private inline fun change(action: String, block: () -> NearbyChange): NearbyChange? = try {
        block().also { deleteStoredMedia(it.orphanedMediaPaths) }
    } catch (error: Exception) {
        Log.e(TAG, "Unable to $action public messages: ${error.message}")
        null
    }

    private fun keepRetention() {
        if (retentionJob?.isActive == true) return
        retentionJob = scope.launch {
            while (true) {
                delay(EXPIRY_CHECK_MS)
                change("expire") {
                    history.expire(now())
                    NearbyChange()
                }
            }
        }
    }
}
