package com.bitchat.android.miniapps

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.bitchat.android.groups.AndroidGroupEnvironment
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupEnvironment
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.nostrPubkeyHex
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.model.PeerNickname
import com.bitchat.android.nostr.RelayPriority
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mini apps on the phone: the library, the sessions of every conversation and the one app on screen.
 *
 * Belongs to [com.bitchat.android.groups.GroupRuntime] and shares its thread, so sessions and the
 * groups they live in never disagree. Panic wipes it along with them.
 */
class MiniApps internal constructor(
    context: Context,
    private val environment: AndroidGroupEnvironment,
    private val sendToGroup: (
        conversationID: String, frame: ByteArray, onlyTo: String?, live: Boolean, sendFar: (fingerprint: String) -> Unit
    ) -> Boolean,
    private val sealForGroup: (conversationID: String, frame: ByteArray) -> ByteArray?,
    private val groupOf: (conversationID: String) -> BitchatGroup?,
    private val scope: CoroutineScope,
    /** Runs something on the thread that owns the sessions, unless a panic wipe comes first. */
    private val post: (() -> Unit) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val library = MiniAppLibrary(
        shipped = { name ->
            runCatching { context.assets.open("${MiniAppLibrary.ASSETS}/$name").use { it.readBytes() } }.getOrNull()
        },
        files = SealedMiniAppFiles.open(context, "library"),
        opened = SealedMiniAppFiles.open(context, "opened")
    )
    private val _sessions = MutableStateFlow<Map<String, MiniAppSessionState>>(emptyMap())
    private var bridge: MiniAppBridge? = null
    /** The page that [bridge] speaks with. While one page gives way to the next, both are there. */
    private var bridgeOwner: Any? = null
    private var refused: (() -> Unit)? = null
    /** Only used on the main thread. */
    private var fetching: Job? = null

    /** What is known of each session, by [MiniAppCoordinator.sessionKey]. */
    val sessions: StateFlow<Map<String, MiniAppSessionState>> = _sessions.asStateFlow()

    private val pins = MiniAppPins(SealedMiniAppFiles.open(context, "pinned")) { environment.nowMs }

    /** The app at the top of each conversation. */
    val pinned: StateFlow<Map<String, PinnedMiniApp>> get() = pins.pins

    val sound = MiniAppSound(context)

    val apps: StateFlow<List<LibraryApp>> get() = library.apps

    private val relayOutbox = MiniAppRelayOutbox(Relays())

    private val coordinator = MiniAppCoordinator(
        Link(),
        SealedMiniAppFiles.open(context, "sessions")
    ) { key, state -> _sessions.update { if (state == null) it - key else it + (key to state) } }

    internal fun start() {
        scope.launch {
            while (!withContext(Dispatchers.IO) { library.load() }) delay(LOAD_RETRY_MS)
        }
        scope.launch {
            while (!coordinator.load()) delay(LOAD_RETRY_MS)
        }
        scope.launch {
            while (!withContext(Dispatchers.IO) { pins.load() }) delay(LOAD_RETRY_MS)
        }
    }

    // The library

    enum class AddResult { ADDED, NOT_AN_APP, NO_SPACE }

    /** Adds one HTML file. [fileName] names it if it has no title. */
    suspend fun add(content: ByteArray, fileName: String): AddResult = withContext(Dispatchers.IO) {
        val app = MiniAppPackage.ofHtml(content) ?: MiniAppPackage.ofHtml(content, fileName)?.let {
            // The name has to be in the file, or it would be lost to everyone who gets it.
            MiniAppPackage.ofHtml(MiniAppLibrary.titled(content, it.manifest.name))
        }
        when {
            app == null -> AddResult.NOT_AN_APP
            library.add(app) == null -> AddResult.NO_SPACE
            else -> AddResult.ADDED
        }
    }

    fun remove(hashHex: String) {
        scope.launch(Dispatchers.IO) { library.remove(hashHex) }
    }

    suspend fun content(hashHex: String): ByteArray? = withContext(Dispatchers.IO) { library.content(hashHex) }

    // Sessions

    /** Starts a new round of an app in a conversation and returns the invite to send there. */
    suspend fun share(conversationID: String, hashHex: String): MiniAppInvite? {
        val content = content(hashHex) ?: return null
        // An app that came from someone else may have no title of its own.
        val name = library.find(hashHex)?.manifest?.name ?: MiniAppLibrary.FALLBACK_NAME
        val app = MiniAppPackage.ofHtml(content, name) ?: return null
        val invite = app.invite(ByteArray(MiniAppInvite.SESSION_ID_BYTES).also(SecureRandom()::nextBytes))
        post { coordinator.share(conversationID, invite) }
        return invite
    }

    /**
     * Gets the app of [invite] from the others, unless we have it. [hostSender] is the sender ID of
     * the invite, or null if it is ours. Called on the main thread, which gets the callbacks too.
     */
    fun fetch(
        conversationID: String,
        invite: MiniAppInvite,
        hostSender: String?,
        onProgress: (Float) -> Unit,
        onResult: (ByteArray?) -> Unit
    ) {
        fetching?.cancel()
        fetching = scope.launch {
            withContext(Dispatchers.IO) {
                library.load()
                library.content(invite.appHex)?.also { library.keepOpened(invite.appHex, it) }
            }?.let { content ->
                main.post { onResult(content) }
                return@launch
            }
            coordinator.fetch(
                conversationID,
                invite,
                host(conversationID, hostSender).orEmpty(),
                onProgress = { main.post { onProgress(it) } },
                onResult = { content ->
                    // Room or not, it can be opened this time.
                    content?.let { MiniAppPackage.ofHtml(it, invite.name) }?.let(library::add)
                    main.post { onResult(content) }
                }
            )
        }
    }

    fun cancelFetch() {
        fetching?.cancel()
        fetching = null
        post { coordinator.cancelFetch() }
    }

    /**
     * Opens the session for the page that is on screen. [emit], [haptic] and [onPlayers] are called
     * on the main thread, in order. [owner] stands for the page: only it can use and close the session.
     */
    fun open(
        owner: Any,
        conversationID: String,
        invite: MiniAppInvite,
        hostSender: String?,
        surroundings: MiniAppSurroundings,
        onPlayers: (here: Int) -> Unit,
        onHoldBack: (isHeld: Boolean) -> Unit,
        haptic: (kind: String) -> Unit,
        emit: (json: String) -> Unit,
        onRefused: () -> Unit,
        /** What was said before cannot be read right now. */
        onUnreadable: () -> Unit
    ) = post {
        if (!coordinator.isReadable(conversationID, invite.sessionHex)) {
            main.post(onUnreadable)
            return@post
        }
        val host = host(conversationID, hostSender)
        val opened = MiniAppBridge(
            coordinator = coordinator,
            conversationID = conversationID,
            hostID = host?.let { MiniAppPlayers.id(invite.sessionID, it) }.orEmpty(),
            isGroup = GroupIds.isGroup(conversationID),
            surroundings = surroundings,
            nowMs = { environment.nowMs },
            onPlayers = { here -> main.post { onPlayers(here) } },
            onHoldBack = { isHeld -> main.post { onHoldBack(isHeld) } },
            haptic = { kind -> main.post { haptic(kind) } },
            emit = { json -> main.post { emit(json) } }
        )
        val isOpen = opened.open(invite)
        bridge = opened.takeIf { isOpen }
        bridgeOwner = owner
        refused = onRefused
        if (isOpen) pins.pin(conversationID, invite, hostSender) else main.post(onRefused)
    }

    /** Takes the app from the top of the chat. Its session goes on, and its invite opens it again. */
    fun unpin(conversationID: String) = post { pins.unpin(conversationID) }

    /** Brings back what [unpin] took away. */
    fun pinAgain(conversationID: String, app: PinnedMiniApp) = post { pins.pin(conversationID, app) }

    /** An app only takes part while it is on screen. */
    fun setOnScreen(owner: Any, isOnScreen: Boolean) = post {
        val current = bridge?.takeIf { bridgeOwner === owner } ?: return@post
        if (!isOnScreen) current.pause() else if (!current.resume()) refused?.let { main.post(it) }
    }

    fun onPageMessage(owner: Any, text: String) = post { if (bridgeOwner === owner) bridge?.onPageMessage(text) }

    fun onSurroundingsChanged(owner: Any, surroundings: MiniAppSurroundings) =
        post { if (bridgeOwner === owner) bridge?.onSurroundingsChanged(surroundings) }

    fun goBack(owner: Any) = post { if (bridgeOwner === owner) bridge?.goBack() }

    fun close(owner: Any) = post {
        if (bridgeOwner !== owner) return@post
        bridge = null
        bridgeOwner = null
        refused = null
        coordinator.close()
    }

    /** The chat was deleted, or that was undone. [forgetConversation] ends it. */
    fun setDeleted(conversationID: String, isDeleted: Boolean) = post {
        coordinator.setDeleted(conversationID, isDeleted)
        pins.setDeleted(conversationID, isDeleted)
        if (isDeleted) relayOutbox.forget(conversationID)
    }

    fun forgetConversation(conversationID: String) = post {
        coordinator.forgetConversation(conversationID)
        relayOutbox.forget(conversationID)
        pins.forget(conversationID)
    }

    // Events, on the thread that owns the sessions

    internal fun onFrame(conversationID: String, fingerprint: String, frame: ByteArray) =
        coordinator.onFrame(conversationID, fingerprint, frame)

    internal fun onPeerConnected(fingerprint: String) = coordinator.onPeerConnected(fingerprint)

    internal fun onRelaysConnected() {
        coordinator.onRelaysConnected()
        relayOutbox.onRelaysConnected()
    }

    internal fun wipe() {
        fetching?.cancel()
        bridge = null
        bridgeOwner = null
        coordinator.wipe()
        relayOutbox.clear()
        library.wipe()
        pins.wipe()
    }

    /** The fingerprint of the person who sent the invite. A group message only names its start. */
    private fun host(conversationID: String, sender: String?): String? = when {
        sender == null -> environment.myFingerprint()
        GroupIds.isGroup(conversationID) ->
            groupOf(conversationID)?.members?.firstOrNull { it.fingerprint.startsWith(sender) }?.fingerprint
        else -> MiniAppCoordinator.directPeer(conversationID)
    }

    private inner class Link : MiniAppEnvironment {
        override val nowMs: Long get() = environment.nowMs

        override fun myFingerprint(): String? = environment.myFingerprint()

        override fun people(conversationID: String): List<MiniAppPerson> {
            val me = environment.myFingerprint() ?: return emptyList()
            val own = MiniAppPerson(me, environment.nickname)
            val peer = MiniAppCoordinator.directPeer(conversationID)
            val others = if (peer != null) {
                listOf(MiniAppPerson(peer, environment.displayName(peer)))
            } else {
                val members = groupOf(conversationID)?.members.orEmpty()
                if (members.none { it.fingerprint == me }) return emptyList()
                members.filter { it.fingerprint != me }.map {
                    MiniAppPerson(it.fingerprint, PeerNickname.orAnonymous(it.nickname, it.fingerprint))
                }
            }
            return listOf(own) + others.filterNot { environment.isBlocked(it.fingerprint) }
        }

        override fun send(
            conversationID: String,
            frame: ByteArray,
            onlyTo: String?,
            live: Boolean,
            everyWay: Boolean
        ): Boolean {
            val peer = MiniAppCoordinator.directPeer(conversationID)
                ?: return sendToGroup(conversationID, frame, onlyTo, live) { sendFar(conversationID, it, frame) }
            if (environment.isBlocked(peer)) return false
            val meshPeerID = environment.connectedPeerID(peer)
            if (meshPeerID != null) environment.sendMiniAppFrame(frame, meshPeerID) else environment.requestSession(peer)
            if (live || meshPeerID != null && !everyWay) return meshPeerID != null
            // The same people that private messages reach over Nostr.
            if (environment.mutualFavoriteNostrPubkeyHex(peer) == null || !environment.isNostrConnected) {
                return meshPeerID != null
            }
            sendFar(conversationID, peer, frame)
            return true
        }

        private fun sendFar(conversationID: String, fingerprint: String, frame: ByteArray) {
            MiniAppFrame.decode(frame)?.let {
                relayOutbox.add(MiniAppRelayOutbox.Recipient(conversationID, fingerprint), it)
            }
        }

        override fun isNearby(fingerprint: String): Boolean = environment.connectedPeerID(fingerprint) != null

        override fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable =
            environment.schedule(delayMs, action)

        override fun app(hashHex: String): ByteArray? = library.content(hashHex)
    }

    private inner class Relays : MiniAppRelayOutbox.Relays {
        override val nowMs: Long get() = environment.nowMs

        override fun waitMs(events: Int): Long? = environment.miniAppRelayWaitMs(events)

        override fun publish(
            to: MiniAppRelayOutbox.Recipient,
            frame: ByteArray,
            isAnswer: Boolean,
            isWanted: () -> Boolean,
            onResult: (Boolean) -> Unit
        ): Boolean {
            // A while may have passed, so who may get it is looked up again.
            if (environment.isBlocked(to.fingerprint)) return false
            // It can wait for hours at the relays of someone who gets blocked meanwhile.
            val isStillWanted = { isWanted() && !environment.isBlocked(to.fingerprint) }
            val priority = if (isAnswer) RelayPriority.RECEIPT else RelayPriority.BACKGROUND
            if (!GroupIds.isGroup(to.conversationID)) {
                val pubkeyHex = environment.mutualFavoriteNostrPubkeyHex(to.fingerprint) ?: return false
                environment.sendMiniAppFrameViaNostr(frame, pubkeyHex, priority, isStillWanted, onResult)
                return true
            }
            val member = groupOf(to.conversationID)?.members?.firstOrNull { it.fingerprint == to.fingerprint }
            val pubkeyHex = member?.let(environment::nostrPubkeyHex) ?: return false
            val payload = sealForGroup(to.conversationID, frame) ?: return false
            environment.sendGroupMiniAppFrameViaNostr(payload, pubkeyHex, to.conversationID, priority, isStillWanted, onResult)
            return true
        }

        override fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable =
            environment.schedule(delayMs, action)
    }

    private companion object {
        const val LOAD_RETRY_MS = 5_000L
    }
}
