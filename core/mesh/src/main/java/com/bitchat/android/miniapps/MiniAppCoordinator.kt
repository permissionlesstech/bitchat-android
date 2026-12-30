package com.bitchat.android.miniapps

import com.bitchat.android.groups.GroupEnvironment
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.concat
import com.bitchat.android.groups.sha256
import com.bitchat.android.miniapps.MiniAppFrame.Body
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.util.hexEncodedString

/** A person of the conversation, ourselves included. */
data class MiniAppPerson(val fingerprint: String, val name: String)

/**
 * What the mini apps need from the rest of BitChat. All calls, timers and callbacks run on the one
 * thread that owns the sessions.
 *
 * A conversation is `contact_<fingerprint>` for a private chat or a group's conversation ID.
 */
interface MiniAppEnvironment {
    val nowMs: Long
    fun myFingerprint(): String?
    /** Everyone in the conversation, or nobody if we are not in it any more. */
    fun people(conversationID: String): List<MiniAppPerson>
    /**
     * Sends [frame] into the conversation, over the mesh and otherwise over the relays. In a group,
     * [onlyTo] is the member it is meant for. A [live] frame goes over the mesh or nowhere.
     * With [everyWay], a private chat uses the relays even if the other person still counts as
     * nearby: it takes a while to notice that someone has gone out of range.
     * Returns whether there was any way to send it.
     */
    fun send(
        conversationID: String,
        frame: ByteArray,
        onlyTo: String? = null,
        live: Boolean = false,
        everyWay: Boolean = false
    ): Boolean
    /** Whether this person is on the mesh right now. */
    fun isNearby(fingerprint: String): Boolean
    fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable
    /** The content of an app that we have. */
    fun app(hashHex: String): ByteArray?
}

/** The app that is on screen. */
interface MiniAppListener {
    fun onMessages(messages: List<MiniAppMessage>)
    fun onLive(from: PlayerID, payload: ByteArray)
    fun onPlayersChanged()
}

/** Someone in the conversation of the open app. */
data class MiniAppPlayer(
    val person: MiniAppPerson,
    /** Has the app open. */
    val isHere: Boolean,
    /** On the mesh, which is the only way for live messages. */
    val isNearby: Boolean
)

/** What a chat shows about a session. */
data class MiniAppSessionState(
    /** Everyone who has opened the app at some time. */
    val participants: Set<PlayerID> = emptySet(),
    val isOpened: Boolean = false,
    val hasNews: Boolean = false
)

/**
 * Keeps the sessions of all mini apps and brings them into agreement with those of the others.
 *
 * Nothing on the way is reliable, so what counts is numbered. Everybody says which numbers they have
 * ([Body.Sync]), and each author sends again what the other lacks. This works whether or not the app
 * is open, so a move made while the other was away is there when they return.
 */
class MiniAppCoordinator(
    private val environment: MiniAppEnvironment,
    private val files: MiniAppFiles,
    /** Gets the [sessionKey] of a session and null once it is gone. */
    private val onStateChanged: (key: String, MiniAppSessionState?) -> Unit = { _, _ -> }
) {
    private class Open(val session: MiniAppSession, val me: PlayerID, val listener: MiniAppListener) {
        /** Who has it open too, and until when we believe it. */
        val here = mutableMapOf<PlayerID, Long>()
        /** When we last asked someone whether they have it open. */
        val askedAtMs = mutableMapOf<String, Long>()
        var people = emptyList<MiniAppPerson>()
        var nearby = emptySet<String>()
    }

    private class Download(
        val conversationID: String,
        val invite: MiniAppInvite,
        /** Fingerprints of those to ask, the one who sent the invite first. */
        val holders: List<String>,
        val onProgress: (Float) -> Unit,
        val onResult: (ByteArray?) -> Unit
    ) {
        val slices = arrayOfNulls<ByteArray>(MiniAppChunks.count(invite.sizeBytes))
        var asked = emptyList<Int>()
        var holder = 0
        /** Since the last slice that arrived. */
        var failures = 0
        var wrongCopies = 0
        var timer: GroupEnvironment.Cancellable? = null
    }

    private val sessions = linkedMapOf<String, MiniAppSession>()
    /** The files that could not be read yet, or null before the first try. */
    private var unread: Set<String>? = null
    /** Conversations that were deleted while some files could not be read. */
    private val deletedUnread = mutableSetOf<String>()
    private var open: Open? = null
    private var download: Download? = null
    private var heartbeat: GroupEnvironment.Cancellable? = null
    private val unsaved = mutableSetOf<String>()
    private var saving: GroupEnvironment.Cancellable? = null
    private val pendingSyncs = mutableSetOf<String>()
    private val lastSentMs = mutableMapOf<Triple<String, Int, String?>, Long>()
    /** In a private chat: the number up to which the other person has confirmed our messages. */
    private val confirmed = mutableMapOf<String, Int>()
    private val retries = mutableMapOf<String, GroupEnvironment.Cancellable>()
    /** In a group: the first of our messages that found no way out. */
    private val unsentFrom = mutableMapOf<String, Int>()
    /** What is left to send after a long answer, by session and person. */
    private val rests = mutableMapOf<Pair<String, String>, GroupEnvironment.Cancellable>()
    private val servedAtMs = mutableMapOf<Triple<String, String, Int>, Long>()

    /** Returns false if the key store did not answer for some sessions. They are left alone until it does. */
    fun load(): Boolean {
        val names = unread ?: files.names()
        if (unread?.isEmpty() == true) return true
        unread = names.filterNotTo(mutableSetOf(), ::load)
        if (unread?.isEmpty() == true) deletedUnread.clear()
        return unread?.isEmpty() == true
    }

    private fun load(name: String): Boolean {
        val stored = files.load(name) ?: return false
        val session = MiniAppSession.decode(stored)
        val isOver = session == null || session.isDeleted || session.conversationID in deletedUnread ||
            environment.nowMs - session.lastActivityMs > MAX_AGE_MS
        if (session == null || isOver) {
            files.delete(name)
        } else {
            sessions[key(session)] = session
            publish(session)
        }
        return true
    }

    /**
     * Whether the session is known, or known to be new. Starting it over while its file cannot be read
     * would use its numbers again and replace what is stored.
     */
    fun isReadable(conversationID: String, sessionHex: String): Boolean {
        load()
        return fileName(sessionKey(conversationID, sessionHex)) !in unread.orEmpty()
    }

    // The app on screen

    /** Remembers that we have shared the app of [invite], so that others can get it from us. */
    fun share(conversationID: String, invite: MiniAppInvite) {
        load()
        val session = session(conversationID, invite.sessionID)
        session.appHashHex = invite.appHex
        save(session)
    }

    /**
     * Opens the session and returns our own ID in it, or null if we are not in the conversation or it
     * is not [isReadable].
     */
    fun open(conversationID: String, invite: MiniAppInvite, listener: MiniAppListener): PlayerID? {
        close()
        val fingerprint = environment.myFingerprint() ?: return null
        val people = environment.people(conversationID)
        if (people.none { it.fingerprint == fingerprint } || !isReadable(conversationID, invite.sessionHex)) return null
        val session = session(conversationID, invite.sessionID)
        val me = MiniAppPlayers.id(invite.sessionID, fingerprint)
        session.appHashHex = invite.appHex
        session.hasNews = false
        session.join(me)
        session.lastActivityMs = environment.nowMs
        save(session)
        open = Open(session, me, listener).also {
            it.people = people
            it.nearby = nearby(people)
        }
        send(session, Body.Here(wantsAnswer = true))
        sendSync(session)
        beat()
        return me
    }

    fun close() {
        val closed = open ?: return
        open = null
        heartbeat?.cancel()
        heartbeat = null
        send(closed.session, Body.Gone)
        flush()
    }

    fun history(): List<MiniAppMessage> = open?.session?.history().orEmpty()

    /** Everyone in the conversation. */
    fun players(): Map<PlayerID, MiniAppPlayer> {
        val current = open ?: return emptyMap()
        return environment.people(current.session.conversationID).associate {
            val id = MiniAppPlayers.id(current.session.sessionID, it.fingerprint)
            id to MiniAppPlayer(
                person = it,
                isHere = id == current.me || id in current.here,
                isNearby = id == current.me || environment.isNearby(it.fingerprint)
            )
        }
    }

    /** Sends a message that counts. Returns null if it is too long, or if there is no room to keep it. */
    fun say(payload: ByteArray): MiniAppEntry? {
        val current = open ?: return null
        if (payload.size !in 1..MiniAppFrame.MAX_PAYLOAD_BYTES) return null
        val session = current.session
        val entry = session.say(current.me, payload) ?: return null
        session.lastActivityMs = environment.nowMs
        // Before anyone else sees it: a number must never be used again for something else.
        if (!saveNow(session)) {
            session.unsay(current.me, entry)
            return null
        }
        current.listener.onMessages(listOf(MiniAppMessage(current.me, entry)))
        val isSent = sendEntries(session, listOf(entry), onlyTo = null)
        if (GroupIds.isGroup(session.conversationID)) {
            if (!isSent) unsentFrom.putIfAbsent(key(session), entry.sequence)
        } else {
            confirmed.putIfAbsent(key(session), entry.sequence)
            retryUntilConfirmed(session, current.me, firstRetryMs(session))
        }
        return entry
    }

    /** What the app has kept for itself in this session. */
    fun note(): ByteArray = open?.session?.note ?: ByteArray(0)

    /** Replaces [note]. Returns false if it is too long or could not be stored. */
    fun keepNote(note: ByteArray): Boolean {
        val session = open?.session ?: return false
        if (note.size > MiniAppSession.MAX_NOTE_BYTES) return false
        val before = session.note
        session.note = note
        // An app keeps what it is about to commit to, so it has to be safe before that goes out.
        if (saveNow(session)) return true
        session.note = before
        return false
    }

    fun sayLive(payload: ByteArray): Boolean {
        val current = open ?: return false
        if (payload.size !in 1..MiniAppFrame.MAX_LIVE_BYTES) return false
        send(current.session, Body.Live(payload), live = true)
        return true
    }

    // Getting the app

    /**
     * Fetches the app of [invite] from the person who sent it, then from anyone else who has it.
     * [onResult] gets the content once its hash is right, or null.
     */
    fun fetch(
        conversationID: String,
        invite: MiniAppInvite,
        hostFingerprint: String,
        onProgress: (Float) -> Unit,
        onResult: (ByteArray?) -> Unit
    ) {
        load()
        cancelFetch()
        val me = environment.myFingerprint()
        val others = environment.people(conversationID).map { it.fingerprint }.filter { it != me }
        val holders = others.sortedByDescending { it == hostFingerprint }
        if (holders.isEmpty()) return onResult(null)
        download = Download(conversationID, invite, holders, onProgress, onResult).also(::askForMore)
    }

    fun cancelFetch() {
        download?.timer?.cancel()
        download = null
    }

    private fun askForMore(current: Download) {
        val holder = current.holders[current.holder % current.holders.size]
        current.asked = current.slices.indices.filter { current.slices[it] == null }.take(SLICES_AT_ONCE)
        val body = Body.Get(MiniAppPlayers.id(current.invite.sessionID, holder), current.invite.appHash, current.asked)
        environment.send(
            current.conversationID, MiniAppFrame(current.invite.sessionID, body).encode(), onlyTo = holder
        )
        waitForSlices(current)
    }

    private fun waitForSlices(current: Download) {
        current.timer?.cancel()
        current.timer = environment.schedule(SLICE_TIMEOUT_MS) {
            if (download !== current) return@schedule
            current.failures += 1
            if (current.failures % ATTEMPTS_PER_HOLDER == 0) current.holder += 1
            if (current.failures >= MAX_FAILURES) finish(current, null) else askForMore(current)
        }
    }

    private fun onChunk(conversationID: String, sessionID: ByteArray, from: String, chunk: Body.Chunk) {
        val current = download ?: return
        val invite = current.invite
        if (current.conversationID != conversationID || !invite.sessionID.contentEquals(sessionID)) return
        if (!invite.appHash.contentEquals(chunk.appHash)) return
        if (from != current.holders[current.holder % current.holders.size]) return
        if (chunk.index !in current.slices.indices || current.slices[chunk.index] != null) return
        current.slices[chunk.index] =
            MiniAppChunks.decode(chunk.data, MiniAppChunks.sliceSize(invite.sizeBytes, chunk.index)) ?: return
        val received = current.slices.filterNotNull()
        current.onProgress(received.size.toFloat() / current.slices.size)
        if (received.size == current.slices.size) {
            val content = concat(*received.toTypedArray())
            val isRight = MiniAppPackage.hash(invite.format, content).contentEquals(invite.appHash)
            if (isRight) return finish(current, content)
            // Someone else may have a good copy.
            current.wrongCopies += 1
            if (current.wrongCopies >= current.holders.size) return finish(current, null)
            current.slices.fill(null)
            current.holder += 1
            current.failures = 0
            askForMore(current)
        } else {
            current.failures = 0
            if (current.asked.all { current.slices[it] != null }) askForMore(current) else waitForSlices(current)
        }
    }

    private fun finish(current: Download, content: ByteArray?) {
        cancelFetch()
        current.onResult(content)
    }

    /** Hands out the app of a session, and no other: nobody can probe which apps we have. */
    private fun onGet(session: MiniAppSession, from: MiniAppPerson, get: Body.Get, me: PlayerID) {
        if (get.holder != me || get.appHash.hexEncodedString() != session.appHashHex) return
        val content = environment.app(session.appHashHex.orEmpty()) ?: return
        val nowMs = environment.nowMs
        servedAtMs.values.removeAll { nowMs - it > SERVE_COOLDOWN_MS }
        get.indexes.take(SLICES_AT_ONCE).forEach { index ->
            if (servedAtMs.put(Triple(session.id, from.fingerprint, index), nowMs) != null) return@forEach
            val data = MiniAppChunks.encode(content, index) ?: return@forEach
            send(session, Body.Chunk(get.appHash, index, data), onlyTo = from.fingerprint)
        }
    }

    // Events

    /** [fingerprint] is whoever the transport has proven to be the sender. */
    fun onFrame(conversationID: String, fingerprint: String, data: ByteArray) {
        load()
        val frame = MiniAppFrame.decode(data) ?: return
        val myFingerprint = environment.myFingerprint() ?: return
        if (fingerprint == myFingerprint) return
        val person = environment.people(conversationID).firstOrNull { it.fingerprint == fingerprint } ?: return
        if (frame.body is Body.Chunk) return onChunk(conversationID, frame.sessionID, fingerprint, frame.body)

        val from = MiniAppPlayers.id(frame.sessionID, fingerprint)
        val me = MiniAppPlayers.id(frame.sessionID, myFingerprint)
        val known = sessions[sessionKey(conversationID, frame.sessionID.hexEncodedString())]
        val startsSession = when (frame.body) {
            is Body.Data, is Body.Here -> true
            // They have said something that never reached us. If only we have, it was deleted here, and
            // stays so: whoever opens the invite again learns from the answer that their messages are lost.
            is Body.Sync -> (frame.body.next[from] ?: 1) > 1
            else -> false
        }
        if (known == null && !startsSession) return
        if (known == null && !isReadable(conversationID, frame.sessionID.hexEncodedString())) return
        val session = known ?: roomFor(conversationID, frame.sessionID) ?: return
        val current = open?.takeIf { it.session === session }
        // Only what an open app sends says that it is open.
        if (current != null && (frame.body is Body.Here || frame.body is Body.Live || from in current.here && frame.body != Body.Gone)) {
            // Those in range keep saying so. Relays are spared that, so there we believe it for longer.
            val until = environment.nowMs + if (environment.isNearby(fingerprint)) PRESENCE_MS else REMOTE_PRESENCE_MS
            if (current.here.put(from, until) == null) current.listener.onPlayersChanged()
        }
        when (val body = frame.body) {
            is Body.Here -> {
                if (session.join(from)) save(session)
                if (current != null && body.wantsAnswer) {
                    send(session, Body.Here(wantsAnswer = false), onlyTo = fingerprint)
                    requestSync(session)
                }
            }
            Body.Gone -> if (current?.here?.remove(from) != null) current.listener.onPlayersChanged()
            is Body.Data -> onData(session, current, from, body)
            is Body.Live -> current?.listener?.onLive(from, body.payload)
            is Body.Sync -> {
                if (current != null && from !in current.here) askWhetherHere(current, fingerprint)
                onSync(session, person, from, me, body)
            }
            is Body.Get -> onGet(session, person, body, me)
            is Body.Chunk -> Unit
        }
    }

    /**
     * A SYNC comes with the app closed as well, so it does not say who is here. But after a lost
     * connection it may be the first we hear of someone, so ask.
     */
    private fun askWhetherHere(current: Open, fingerprint: String) {
        val nowMs = environment.nowMs
        if (nowMs - (current.askedAtMs[fingerprint] ?: 0) < ASK_COOLDOWN_MS) return
        current.askedAtMs[fingerprint] = nowMs
        send(current.session, Body.Here(wantsAnswer = true), onlyTo = fingerprint, everyWay = true)
    }

    private fun onData(session: MiniAppSession, current: Open?, from: PlayerID, data: Body.Data) {
        val before = session.next(from)
        val ready = session.add(from, data.entries)
        if (ready.isNotEmpty()) {
            session.lastActivityMs = environment.nowMs
            if (current == null) session.hasNews = true
            save(session)
            current?.listener?.onMessages(ready.map { MiniAppMessage(from, it) })
        } else if (session.next(from) != before) {
            // Their log was closed, and stays so.
            save(session)
        }
        // In a private chat this confirms the message. In a group only a gap is worth a word.
        if (!GroupIds.isGroup(session.conversationID) || session.hasGap()) requestSync(session)
    }

    private fun onSync(session: MiniAppSession, person: MiniAppPerson, from: PlayerID, me: PlayerID, sync: Body.Sync) {
        val theyNeed = sync.next[me] ?: 1
        // Storage is lost as a whole or not at all, so whoever still has something of theirs has all of it.
        val isLost = theyNeed != MiniAppSession.NOTHING_MORE && theyNeed > 1 && session.next(me) == 1
        if (isLost && !session.hasLostOwn) {
            session.hasLostOwn = true
            save(session)
        }
        if (!GroupIds.isGroup(session.conversationID)) {
            // An older SYNC may arrive after a newer one.
            confirmed[key(session)] = maxOf(theyNeed, confirmed[key(session)] ?: 1)
            if (theyNeed >= session.next(me)) retries.remove(key(session))?.cancel()
        }
        val nowMs = environment.nowMs
        lastSentMs.values.removeAll { nowMs - it > RESEND_COOLDOWN_MS }
        // What was sent a moment ago is still on its way.
        val missing = session.entries(me, theyNeed).filter { entry ->
            Triple(key(session), entry.sequence, null) !in lastSentMs &&
                Triple(key(session), entry.sequence, person.fingerprint) !in lastSentMs
        }
        sendInParts(session, missing, person.fingerprint)
        if ((sync.next[from] ?: 1) > session.next(from)) requestSync(session)
    }

    /** A long history goes out bit by bit, as nobody may be there to ask for the rest. */
    private fun sendInParts(session: MiniAppSession, entries: List<MiniAppEntry>, to: String) {
        val rest = key(session) to to
        if (entries.isEmpty()) return
        rests.remove(rest)?.cancel()
        val isSent = sendEntries(session, entries.take(MAX_RESENT), onlyTo = to)
        val left = entries.drop(MAX_RESENT)
        if (!isSent || left.isEmpty()) return
        rests[rest] = environment.schedule(PART_DELAY_MS) {
            rests.remove(rest)
            if (sessions[key(session)] === session) sendInParts(session, left, to)
        }
    }

    /** A person came back into range, or their Noise session came up. */
    fun onPeerConnected(fingerprint: String) {
        load()
        sessions.values.toList().forEach { session ->
            val isOpen = open?.session === session
            if (GroupIds.isGroup(session.conversationID)) {
                sendUnsent(session)
                val isMember = isOpen && environment.people(session.conversationID).any { it.fingerprint == fingerprint }
                if (isMember) {
                    send(session, Body.Here(wantsAnswer = true), onlyTo = fingerprint)
                    requestSync(session)
                }
                return@forEach
            }
            if (session.conversationID != directConversation(fingerprint)) return@forEach
            if (isOpen) {
                send(session, Body.Here(wantsAnswer = true))
                requestSync(session)
            }
            resendUnconfirmed(session)
        }
    }

    /** Relays are there again. */
    fun onRelaysConnected() {
        load()
        open?.session?.let {
            send(it, Body.Here(wantsAnswer = true))
            requestSync(it)
        }
        sessions.values.toList().forEach {
            if (GroupIds.isGroup(it.conversationID)) sendUnsent(it) else resendUnconfirmed(it)
        }
    }

    private fun sendUnsent(session: MiniAppSession) {
        val from = unsentFrom[key(session)] ?: return
        val me = MiniAppPlayers.id(session.sessionID, environment.myFingerprint() ?: return)
        if (sendEntries(session, session.entries(me, from), onlyTo = null)) unsentFrom.remove(key(session))
    }

    /** The chat was deleted, or that was undone. If BitChat ends in between, its sessions stay deleted. */
    fun setDeleted(conversationID: String, isDeleted: Boolean) {
        if (!load() && isDeleted) deletedUnread += conversationID else deletedUnread -= conversationID
        sessions.values.filter { it.conversationID == conversationID }.forEach {
            it.isDeleted = isDeleted
            saveNow(it)
        }
    }

    fun forgetConversation(conversationID: String) {
        if (!load()) deletedUnread += conversationID
        if (open?.session?.conversationID == conversationID) close()
        if (download?.conversationID == conversationID) cancelFetch()
        sessions.values.filter { it.conversationID == conversationID }.forEach(::forget)
    }

    /** Leaves memory at once. The files go with the key and the rest of the sandbox. */
    fun wipe() {
        heartbeat?.cancel()
        saving?.cancel()
        cancelFetch()
        retries.values.forEach { it.cancel() }
        rests.values.forEach { it.cancel() }
        rests.clear()
        open = null
        unsaved.clear()
        sessions.values.toList().forEach(::forget)
        unread.orEmpty().forEach(files::delete)
        unread = emptySet()
        deletedUnread.clear()
        pendingSyncs.clear()
        lastSentMs.clear()
        servedAtMs.clear()
    }

    // Sending

    private fun send(
        session: MiniAppSession,
        body: Body,
        onlyTo: String? = null,
        live: Boolean = false,
        everyWay: Boolean = false
    ) = environment.send(session.conversationID, MiniAppFrame(session.sessionID, body).encode(), onlyTo, live, everyWay)

    /** As few frames as possible, since a frame costs more than what is in it. */
    private fun sendEntries(
        session: MiniAppSession,
        entries: List<MiniAppEntry>,
        onlyTo: String?,
        everyWay: Boolean = false
    ): Boolean {
        var isSent = true
        val batch = mutableListOf<MiniAppEntry>()
        var size = 0
        fun flush() {
            if (batch.isNotEmpty()) isSent = send(session, Body.Data(batch.toList()), onlyTo, everyWay = everyWay) && isSent
            batch.clear()
            size = 0
        }
        entries.forEach { entry ->
            if (size + entry.payload.size > MiniAppFrame.MAX_BATCH_BYTES) flush()
            batch += entry
            size += entry.payload.size + 10
            lastSentMs[Triple(key(session), entry.sequence, onlyTo)] = environment.nowMs
        }
        flush()
        return isSent
    }

    private fun sendSync(session: MiniAppSession, live: Boolean = false) =
        send(session, Body.Sync(session.nextByAuthor()), live = live)

    /** Says what we have in a moment, once for everything that arrives until then. */
    private fun requestSync(session: MiniAppSession) {
        if (!pendingSyncs.add(key(session))) return
        environment.schedule(SYNC_DELAY_MS) {
            if (pendingSyncs.remove(key(session)) && sessions[key(session)] === session) sendSync(session)
        }
    }

    /** The mesh confirms within a second. Over the relays that takes several. */
    private fun firstRetryMs(session: MiniAppSession): Long {
        val peer = directPeer(session.conversationID)
        return if (peer != null && environment.isNearby(peer)) MESH_RETRY_MS else RELAY_RETRY_MS
    }

    private fun retryUntilConfirmed(session: MiniAppSession, me: PlayerID, delayMs: Long) {
        retries.remove(key(session))?.cancel()
        retries[key(session)] = environment.schedule(delayMs) {
            retries.remove(key(session))
            if (sessions[key(session)] !== session) return@schedule
            val waiting = session.entries(me, confirmed[key(session)] ?: 1)
            if (waiting.isEmpty()) return@schedule
            // What was lost on the mesh may have been lost because they are gone.
            sendEntries(session, waiting.take(MAX_RESENT), onlyTo = null, everyWay = delayMs > SYNC_DELAY_MS)
            if (delayMs < LAST_RETRY_MS) retryUntilConfirmed(session, me, maxOf(delayMs * 3, MESH_RETRY_MS))
        }
    }

    private fun resendUnconfirmed(session: MiniAppSession) {
        if (GroupIds.isGroup(session.conversationID)) return
        val me = MiniAppPlayers.id(session.sessionID, environment.myFingerprint() ?: return)
        val confirmedNext = confirmed[key(session)]
        if (confirmedNext == null) {
            // After a restart we do not know what arrived. Ask instead of sending everything again.
            val isRecent = environment.nowMs - session.lastActivityMs < RESUME_MS
            if (isRecent && session.next(me) > 1) requestSync(session)
            return
        }
        if (confirmedNext < session.next(me)) retryUntilConfirmed(session, me, SYNC_DELAY_MS)
    }

    private fun nearby(people: List<MiniAppPerson>): Set<String> =
        people.map { it.fingerprint }.filterTo(mutableSetOf(), environment::isNearby)

    /** While the app is open in range, keeps saying so, and notices when the last message got lost. */
    private fun beat() {
        heartbeat = environment.schedule(HEARTBEAT_MS) {
            val current = open ?: return@schedule
            sendSync(current.session, live = true)
            val nowMs = environment.nowMs
            val people = environment.people(current.session.conversationID)
            // Someone we heard on the mesh and who went quiet may only have gone out of range.
            people.forEach {
                val until = current.here[MiniAppPlayers.id(current.session.sessionID, it.fingerprint)] ?: return@forEach
                if (until - nowMs < QUIET_MS) askWhetherHere(current, it.fingerprint)
            }
            val hasLeft = current.here.values.removeAll { it < nowMs }
            val nearby = nearby(people)
            if (hasLeft || people != current.people || nearby != current.nearby) {
                current.people = people
                current.nearby = nearby
                current.listener.onPlayersChanged()
            }
            beat()
        }
    }

    // Sessions

    /** The session that someone else begins, or null if there is only room at the cost of one we have opened. */
    private fun roomFor(conversationID: String, sessionID: ByteArray): MiniAppSession? {
        val inConversation = sessions.values.filter { it.conversationID == conversationID }
        val isFull = inConversation.size >= MAX_PER_CONVERSATION && inConversation.all { it.appHashHex != null }
        return if (isFull) null else session(conversationID, sessionID)
    }

    private fun session(conversationID: String, sessionID: ByteArray): MiniAppSession =
        sessions.getOrPut(sessionKey(conversationID, sessionID.hexEncodedString())) {
            val inConversation = sessions.values.filter { it.conversationID == conversationID }
            if (inConversation.size >= MAX_PER_CONVERSATION) {
                // What we have never opened goes first, so nobody can push out what we have.
                inConversation.filter { it !== open?.session }
                    .minWithOrNull(compareBy({ it.appHashHex != null }, { it.lastActivityMs }))
                    ?.let(::forget)
            }
            val unopened = sessions.values.filter { it.appHashHex == null }
            if (unopened.size >= MAX_UNOPENED) unopened.minByOrNull { it.lastActivityMs }?.let(::forget)
            MiniAppSession(conversationID, sessionID, environment.nowMs)
        }

    private fun forget(session: MiniAppSession) {
        sessions.remove(key(session))
        unsaved.remove(key(session))
        confirmed.remove(key(session))
        unsentFrom.remove(key(session))
        retries.remove(key(session))?.cancel()
        rests.keys.filter { it.first == key(session) }.forEach { rests.remove(it)?.cancel() }
        files.delete(fileName(session))
        onStateChanged(key(session), null)
    }

    private fun save(session: MiniAppSession) {
        publish(session)
        unsaved += key(session)
        if (saving != null) return
        saving = environment.schedule(SAVE_DELAY_MS) { flush() }
    }

    /** Returns whether [session] is stored. If not, it stays marked as unsaved. */
    private fun saveNow(session: MiniAppSession): Boolean {
        publish(session)
        val isStored = files.save(fileName(session), session.encode())
        if (isStored) unsaved -= key(session) else save(session)
        return isStored
    }

    /** Writes what has changed. What cannot be written now is tried again with the next change. */
    fun flush() {
        saving?.cancel()
        saving = null
        unsaved.removeAll { key -> sessions[key]?.let { files.save(fileName(it), it.encode()) } ?: true }
    }

    private fun publish(session: MiniAppSession) =
        onStateChanged(
            key(session),
            MiniAppSessionState(session.participants, session.appHashHex != null, session.hasNews)
        )

    private fun key(session: MiniAppSession) = sessionKey(session.conversationID, session.id)

    private fun fileName(session: MiniAppSession) = fileName(key(session))

    private fun fileName(key: String) = sha256(key.toByteArray()).hexEncodedString()

    companion object {
        /** The same session ID in another conversation is another session. */
        fun sessionKey(conversationID: String, sessionID: String): String = "$conversationID/$sessionID"

        fun directConversation(fingerprint: String): String = "contact_$fingerprint"

        /** The other person of a private chat, or null for a group. */
        fun directPeer(conversationID: String): String? =
            conversationID.removePrefix("contact_").takeIf { it != conversationID }

        const val MAX_PER_CONVERSATION = 32
        private const val MAX_UNOPENED = 100
        private const val MAX_AGE_MS = 30 * 24 * 60 * 60 * 1000L
        private const val SYNC_DELAY_MS = 250L
        private const val SAVE_DELAY_MS = 1_000L
        private const val RESEND_COOLDOWN_MS = 3_000L
        private const val MESH_RETRY_MS = 2_000L
        private const val RELAY_RETRY_MS = 8_000L
        private const val LAST_RETRY_MS = 100_000L
        private const val MAX_RESENT = 200
        private const val PART_DELAY_MS = 2_000L
        private const val HEARTBEAT_MS = 15_000L
        private const val ASK_COOLDOWN_MS = 12_000L
        private const val PRESENCE_MS = 50_000L
        /** This long before we stop believing it. */
        private const val QUIET_MS = 25_000L
        private const val REMOTE_PRESENCE_MS = 10 * 60 * 1000L
        private const val RESUME_MS = 3 * 24 * 60 * 60 * 1000L
        private const val SLICES_AT_ONCE = 4
        private const val SLICE_TIMEOUT_MS = 12_000L
        private const val SERVE_COOLDOWN_MS = 4_000L
        private const val ATTEMPTS_PER_HOLDER = 2
        private const val MAX_FAILURES = 8
    }
}
