package com.bitchat.android.miniapps

import com.bitchat.android.model.MiniAppInvite
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/** What a mini app can learn about where it runs. */
data class MiniAppSurroundings(
    val language: String,
    val isDark: Boolean,
    /** CSS colours by the name the app sees them under. */
    val colors: Map<String, String>,
    /** Whether the person wants to hear apps. */
    val hasSound: Boolean = true
)

/**
 * Speaks with the page of a mini app: `bitchat.js` on one side, the session on the other.
 *
 * Everything that comes from the page is untrusted, and so is what other people's copies send. Values
 * stay the JSON text they were and are never made part of a script. Runs on the thread that owns the
 * sessions. Specified in `docs/MINI_APPS_V1.md`.
 */
class MiniAppBridge(
    private val coordinator: MiniAppCoordinator,
    private val conversationID: String,
    private val hostID: PlayerID,
    private val isGroup: Boolean,
    private var surroundings: MiniAppSurroundings,
    private val nowMs: () -> Long,
    private val onPlayers: (here: Int) -> Unit,
    /** Whether the page takes the next Back, for example to close a sheet, see [goBack]. */
    private val onHoldBack: (isHeld: Boolean) -> Unit,
    private val haptic: (kind: String) -> Unit,
    private val emit: (json: String) -> Unit
) : MiniAppListener {
    private var me: PlayerID? = null
    private var isStarted = false
    private var invite: MiniAppInvite? = null
    /** Whether the page is off screen. The session is closed meanwhile, as for anyone who leaves. */
    private var isPaused = false
    /** The call to start that came while the page was off screen. */
    private var waitingStart: Int? = null
    /** The number of the last message from each author that the page has got. */
    private val delivered = mutableMapOf<PlayerID, Int>()
    private val sending = Allowance(perSecond = 8.0, burst = 30.0)
    private val sendingLive = Allowance(perSecond = 20.0, burst = 40.0)
    private val saving = Allowance(perSecond = 2.0, burst = 10.0)
    private val buzzing = Allowance(perSecond = 5.0, burst = 5.0)

    /** Opens the session. Returns false if we are no longer in the conversation. */
    fun open(invite: MiniAppInvite): Boolean {
        me = coordinator.open(conversationID, invite, this) ?: return false
        this.invite = invite
        onPlayers(1)
        return true
    }

    /** Leaves the session until [resume]. The page stays as it is. */
    fun pause() {
        if (isPaused) return
        isPaused = true
        coordinator.close()
    }

    /** Opens the session again and hands over what was said meanwhile. Returns false like [open]. */
    fun resume(): Boolean {
        if (!isPaused) return true
        if (!open(invite ?: return false)) return false
        isPaused = false
        waitingStart?.let(::start)
        waitingStart = null
        val missed = coordinator.history().filter { it.entry.sequence > (delivered[it.from] ?: 0) }
        if (missed.isNotEmpty()) onMessages(missed)
        onPlayersChanged()
        return true
    }

    fun onPageMessage(text: String) {
        if (text.length > MAX_MESSAGE_CHARACTERS) return
        val message = try {
            JsonParser.parseString(text) as? JsonObject
        } catch (_: JsonParseException) {
            null
        } ?: return
        val id = message.number("id") ?: return
        when (message.string("call")) {
            "start" -> if (isPaused) waitingStart = id else start(id)
            "send" -> answer(id) { send(message.string("json")) }
            "save" -> answer(id) { save(message.string("json")) }
            "live" -> answer(id) { sendLive(message.string("json")) }
            "back" -> onHoldBack(message.get("held")?.takeIf { it.isJsonPrimitive }?.asBoolean == true)
            "haptic" -> if (buzzing.take(nowMs())) haptic(message.string("kind").orEmpty())
        }
    }

    fun onSurroundingsChanged(changed: MiniAppSurroundings) {
        val before = surroundings
        surroundings = changed
        if (!isStarted) return
        if (changed.hasSound != before.hasSound) event("sound") { addProperty("sound", changed.hasSound) }
        if (changed.copy(hasSound = before.hasSound) != before) event("theme") { add("theme", theme()) }
    }

    /** One Back for the page. It has to ask again for the next one, so a page that hangs cannot keep anyone. */
    fun goBack() {
        onHoldBack(false)
        if (isStarted) event("back") {}
    }

    private fun start(id: Int) {
        val ownID = me ?: return
        isStarted = true
        val history = coordinator.history()
        noteDelivered(history)
        emitObject {
            addProperty("reply", id)
            add("value", JsonObject().apply {
                addProperty("me", ownID)
                addProperty("host", hostID)
                addProperty("kind", if (isGroup) "group" else "direct")
                addProperty("language", surroundings.language)
                add("theme", theme())
                addProperty("sound", surroundings.hasSound)
                add("players", players())
                add("messages", messages(history))
                addProperty("saved", coordinator.note().decodeToString())
            })
        }
    }

    private fun send(json: String?): JsonObject {
        val payload = payload(json, MiniAppFrame.MAX_PAYLOAD_BYTES)
        if (!sending.take(nowMs())) throw Refused("too fast")
        val entry = coordinator.say(payload) ?: throw Refused("no space left in this session")
        return JsonObject().apply { addProperty("seq", entry.sequence) }
    }

    private fun save(json: String?): JsonObject {
        val note = payload(json, MiniAppSession.MAX_NOTE_BYTES)
        if (!saving.take(nowMs())) throw Refused("too fast")
        if (!coordinator.keepNote(note)) throw Refused("could not be saved")
        return JsonObject()
    }

    private fun sendLive(json: String?): JsonObject {
        val payload = payload(json, MiniAppFrame.MAX_LIVE_BYTES)
        // Dropped without a word: the next one says more anyway.
        if (sendingLive.take(nowMs())) coordinator.sayLive(payload)
        return JsonObject()
    }

    private fun payload(json: String?, maxBytes: Int): ByteArray {
        if (!isStarted) throw Refused("call start() first")
        if (isPaused) throw Refused("not on screen")
        val payload = json?.toByteArray() ?: throw Refused("not a JSON value")
        if (payload.isEmpty()) throw Refused("not a JSON value")
        if (payload.size > maxBytes) throw Refused("longer than $maxBytes bytes")
        return payload
    }

    override fun onMessages(messages: List<MiniAppMessage>) {
        // Those that arrive before the app has started are in the history it starts with.
        if (!isStarted) return
        noteDelivered(messages)
        event("messages") { add("messages", messages(messages)) }
    }

    private fun noteDelivered(messages: List<MiniAppMessage>) =
        messages.forEach { delivered[it.from] = maxOf(it.entry.sequence, delivered[it.from] ?: 0) }

    override fun onLive(from: PlayerID, payload: ByteArray) {
        if (!isStarted) return
        event("live") {
            addProperty("from", from)
            addProperty("json", payload.decodeToString())
        }
    }

    override fun onPlayersChanged() {
        onPlayers(coordinator.players().values.count { it.isHere })
        if (isStarted) event("players") { add("players", players()) }
    }

    private fun messages(messages: List<MiniAppMessage>) = JsonArray().apply {
        messages.forEach { message ->
            add(JsonObject().apply {
                addProperty("from", message.from)
                addProperty("seq", message.entry.sequence)
                addProperty("clock", message.entry.clock)
                addProperty("json", message.entry.payload.decodeToString())
            })
        }
    }

    private fun players() = JsonArray().apply {
        coordinator.players().forEach { (id, player) ->
            add(JsonObject().apply {
                addProperty("id", id)
                addProperty("name", player.person.name)
                addProperty("here", player.isHere)
                addProperty("near", player.isNearby)
                addProperty("host", id == hostID)
                addProperty("me", id == me)
            })
        }
    }

    private fun theme() = JsonObject().apply {
        addProperty("dark", surroundings.isDark)
        add("colors", JsonObject().apply { surroundings.colors.forEach(::addProperty) })
    }

    private class Refused(message: String) : Exception(message)

    private fun answer(id: Int, action: () -> JsonObject) = try {
        val value = action()
        emitObject {
            addProperty("reply", id)
            add("value", value)
        }
    } catch (refused: Refused) {
        emitObject {
            addProperty("reply", id)
            addProperty("error", refused.message)
        }
    }

    private fun event(type: String, content: JsonObject.() -> Unit) = emitObject {
        addProperty("event", type)
        content()
    }

    private fun emitObject(content: JsonObject.() -> Unit) = emit(JsonObject().apply(content).toString())

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.number(name: String): Int? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.let { runCatching { it.asInt }.getOrNull() }

    /** Lets a [burst] through and then [perSecond]. Others share the air with us. */
    private class Allowance(private val perSecond: Double, private val burst: Double) {
        private var left = burst
        private var lastMs: Long? = null

        fun take(nowMs: Long): Boolean {
            val elapsedMs = (nowMs - (lastMs ?: nowMs)).coerceAtLeast(0)
            lastMs = nowMs
            left = minOf(burst, left + elapsedMs * perSecond / 1000)
            if (left < 1) return false
            left -= 1
            return true
        }
    }

    private companion object {
        /** A payload whose every character had to be escaped still fits. */
        const val MAX_MESSAGE_CHARACTERS = 6 * MiniAppSession.MAX_NOTE_BYTES + 256
    }
}
