package com.bitchat.android.ui.notices

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import com.bitchat.android.R
import com.bitchat.android.board.BoardPost
import com.bitchat.android.board.MeshBoardTraffic
import com.bitchat.android.board.MeshNoticeBoard
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.notices.Notice
import com.bitchat.android.notices.NoticeAuthors
import com.bitchat.android.notices.NoticeDraft
import com.bitchat.android.notices.NoticeMemory
import com.bitchat.android.notices.NoticesState
import com.bitchat.android.notices.isLiveOnMeshBoard
import com.bitchat.android.notices.organizeNotices
import com.bitchat.android.services.DataManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.session.ChatSessionScope
import com.bitchat.android.chat.session.MeshAccess
import com.bitchat.android.chat.session.PrivateChatSession
import com.bitchat.android.util.toHexString
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The notices on the mesh board, for the notices page, its row in Channels and the strip in chat. */
@HiltViewModel
class NoticesViewModel internal constructor(
    posts: Flow<List<BoardPost>>,
    private val board: MeshNoticeBoard,
    private val authors: NoticeAuthors,
    private val memory: NoticeMemory,
    /** Emits when someone comes, goes or changes their name. */
    people: Flow<Any>,
    /** Emits when someone is blocked or unblocked. */
    blockListChanges: Flow<Any>,
    private val blockedFingerprints: () -> Set<String>,
    private val blockPerson: (fingerprint: String) -> Unit,
    private val nickname: () -> String,
    /** Ends before a panic wipe, so that nothing here can start the mesh again during it. */
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
    private val clockMs: () -> Long
) : ViewModel() {

    @Inject
    constructor(
        meshAccess: MeshAccess,
        identity: SecureIdentityStateManager,
        memory: NoticeMemory,
        chatState: ChatState,
        dataManager: DataManager,
        privateChatSession: PrivateChatSession,
        sessionScope: ChatSessionScope
    ) : this(
        posts = MeshBoardTraffic.store?.posts ?: flowOf(emptyList()),
        board = MeshNoticeBoard({ meshAccess.unified }),
        authors = NoticeAuthors({ meshAccess.unified }, identity::getAuthenticatedSigningKey, memory),
        memory = memory,
        people = chatState.peerNicknames,
        blockListChanges = DataManager.blockListVersionFlow,
        blockedFingerprints = dataManager::blockedUsers,
        blockPerson = { fingerprint ->
            ContactIdentityResolver.contactConversationIdForFingerprint(fingerprint)
                ?.let(privateChatSession::blockPerson)
        },
        nickname = chatState::getNicknameValue,
        scope = sessionScope.scope,
        worker = Dispatchers.IO,
        clockMs = System::currentTimeMillis
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<NoticesState> = flow {
        emitAll(combine(posts, memory.contents, people, blockListChanges) { all, remembered, _, _ -> all to remembered })
    }
        .transformLatest { (all, remembered) ->
            // Again whenever the next notice expires.
            while (true) {
                val now = clockMs()
                val live = all.filter { it.isLiveOnMeshBoard(now) }
                emit(organize(live, remembered, now))
                val nextExpiryMs = live.minOfOrNull { it.expiresAtMs.toLong() } ?: break
                delay(nextExpiryMs - now)
            }
        }
        .flowOn(worker)
        .stateIn(scope, SharingStarted.WhileSubscribed(STOP_DELAY_MS), NoticesState())

    internal val draft: NoticeDraft = NoticeDraft.current

    private val _error = MutableStateFlow<Int?>(null)

    /** Text for what last went wrong. */
    @get:StringRes
    val error: StateFlow<Int?> = _error.asStateFlow()

    private fun organize(live: List<BoardPost>, remembered: NoticeMemory.Contents, nowMs: Long): NoticesState {
        if (live.isEmpty()) return NoticesState()
        val blocked = blockedFingerprints()
        val fingerprints = authors.find(live, blocked)
        return organizeNotices(
            posts = live,
            nowMs = nowMs,
            memory = remembered,
            isOwn = board::isOwn,
            fingerprintOf = { fingerprints[it.authorSigningKey.toHexString()] },
            isBlocked = { it in blocked }
        )
    }

    /** Posts the draft. The text stays in the field if that fails. */
    fun post() {
        val text = draft.text
        val lifetime = draft.lifetime
        val lifetimeMs = lifetime.durationSeconds?.times(1000) ?: return
        val isUrgent = draft.isUrgent
        if (text.isBlank()) return
        // Cleared right away, so that a second tap does not post it again.
        draft.clear()
        scope.launch {
            val isPosted = withContext(worker) { board.post(text, nickname(), lifetimeMs, isUrgent) }
            _error.value = if (isPosted) null else R.string.place_feed_error_not_posted
            if (!isPosted && draft.text.isEmpty()) {
                draft.text = text
                draft.lifetime = lifetime
                draft.isUrgent = isUrgent
            }
        }
    }

    fun delete(notice: Notice) {
        scope.launch {
            val isDeleted = withContext(worker) { board.delete(notice.post) }
            _error.value = if (isDeleted) null else R.string.place_feed_error_not_deleted
        }
    }

    /** Takes a notice off this phone's page. It still travels on to others. */
    fun hide(notice: Notice) {
        scope.launch(worker) { memory.hide(notice) }
    }

    /** Blocks whoever wrote it, everywhere in the app. */
    fun block(notice: Notice) {
        notice.authorFingerprint?.let(blockPerson)
    }

    fun markSeen(notices: List<Notice>) {
        if (notices.isEmpty()) return
        scope.launch(worker) { memory.markSeen(notices) }
    }

    fun clearError() {
        _error.value = null
    }

    private companion object {
        /** Long enough to turn the phone or open the page without starting over. */
        const val STOP_DELAY_MS = 5_000L
    }
}
