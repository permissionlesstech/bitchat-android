package com.bitchat.android.miniapps

import com.bitchat.android.model.MiniAppInvite
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The app that stays at the top of a chat: the one that was opened there last. */
data class PinnedMiniApp(
    val invite: String,
    /** Sender ID of whoever sent the invite, or null if we did. */
    val host: String?,
    val openedAtMs: Long
)

/** The pinned app of each conversation, sealed like the sessions. */
internal class MiniAppPins(private val files: MiniAppFiles, private val nowMs: () -> Long) {
    private val _pins = MutableStateFlow<Map<String, PinnedMiniApp>>(emptyMap())
    val pins: StateFlow<Map<String, PinnedMiniApp>> = _pins.asStateFlow()
    private var isLoaded = false
    /** What was closed or deleted before the file could be read. */
    private val removedUnread = mutableSetOf<String>()

    /** Returns false if the key store did not answer. What is stored is left alone until it does. */
    @Synchronized
    fun load(): Boolean {
        if (isLoaded) return true
        val stored = if (FILE in files.names()) files.load(FILE) ?: return false else ByteArray(0)
        isLoaded = true
        val before = decode(stored).filter { (conversationID, pin) ->
            conversationID !in removedUnread && nowMs() - pin.openedAtMs < MAX_AGE_MS
        }
        val sinceStart = _pins.value
        _pins.value = before + sinceStart
        if (sinceStart.isNotEmpty() || removedUnread.isNotEmpty()) save()
        removedUnread.clear()
        return true
    }

    fun pin(conversationID: String, invite: MiniAppInvite, host: String?) =
        pin(conversationID, PinnedMiniApp(invite.encode(), host, nowMs()))

    @Synchronized
    fun pin(conversationID: String, app: PinnedMiniApp) {
        load()
        _pins.value += conversationID to app
        save()
    }

    @Synchronized
    fun unpin(conversationID: String) {
        if (!load()) removedUnread += conversationID
        if (conversationID !in _pins.value) return
        _pins.value -= conversationID
        save()
    }

    /** Of chats that were deleted and can still come back. In the file they are gone already. */
    private val deleted = mutableMapOf<String, PinnedMiniApp>()

    @Synchronized
    fun setDeleted(conversationID: String, isDeleted: Boolean) {
        if (isDeleted) {
            load()
            _pins.value[conversationID]?.let { deleted[conversationID] = it }
            unpin(conversationID)
        } else {
            deleted.remove(conversationID)?.let { pin(conversationID, it) }
        }
    }

    @Synchronized
    fun forget(conversationID: String) {
        deleted.remove(conversationID)
        unpin(conversationID)
    }

    @Synchronized
    fun wipe() {
        deleted.clear()
        files.names().forEach(files::delete)
        removedUnread.clear()
        isLoaded = true
        _pins.value = emptyMap()
    }

    private fun save() {
        if (!isLoaded) return
        val pins = _pins.value
        if (pins.isEmpty()) return files.delete(FILE)
        files.save(FILE, encode(pins))
    }

    private fun encode(pins: Map<String, PinnedMiniApp>): ByteArray = JsonArray().apply {
        pins.forEach { (conversationID, pin) ->
            add(JsonObject().apply {
                addProperty("chat", conversationID)
                addProperty("invite", pin.invite)
                pin.host?.let { addProperty("host", it) }
                addProperty("at", pin.openedAtMs)
            })
        }
    }.toString().toByteArray()

    private fun decode(bytes: ByteArray): Map<String, PinnedMiniApp> = runCatching {
        JsonParser.parseString(bytes.decodeToString()).asJsonArray.map { it.asJsonObject }.associate {
            it["chat"].asString to PinnedMiniApp(it["invite"].asString, it["host"]?.asString, it["at"].asLong)
        }
    }.getOrDefault(emptyMap())

    private companion object {
        const val FILE = "pins"
        /** As long as a session without any activity is kept. */
        const val MAX_AGE_MS = 30 * 24 * 60 * 60 * 1000L
    }
}
