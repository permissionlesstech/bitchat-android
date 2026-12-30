package com.bitchat.android.ui.notices

import com.bitchat.android.R
import com.bitchat.android.board.BoardPost
import com.bitchat.android.board.BoardTombstone
import com.bitchat.android.board.BoardWire
import com.bitchat.android.board.MeshNoticeBoard
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.nostr.placefeed.PostExpiry
import com.bitchat.android.notices.HOUR_MS
import com.bitchat.android.notices.NOW_MS
import com.bitchat.android.notices.NoticeAuthors
import com.bitchat.android.notices.NoticeDraft
import com.bitchat.android.notices.NoticeMemory
import com.bitchat.android.notices.fingerprint
import com.bitchat.android.notices.noiseKey
import com.bitchat.android.notices.post
import com.bitchat.android.notices.signingKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

@OptIn(ExperimentalCoroutinesApi::class)
class NoticesViewModelTest {
    private val me = 1
    private val alice = 2
    private val posts = MutableStateFlow<List<BoardPost>>(emptyList())
    private val blockListVersion = MutableStateFlow(0L)
    private val blocked = mutableSetOf<String>()
    private val sent = mutableListOf<BoardWire>()
    private var canSign = true
    private val mesh = mock<MeshService> {
        on { getSigningPublicKey() } doReturn signingKey(me)
        on { signData(any()) } doAnswer { if (canSign) ByteArray(64) else null }
        on { sendBoardPayload(any()) } doAnswer { sent.add(BoardWire.decode(it.getArgument(0))!!) }
        on { getPeerNicknames() } doReturn mapOf("$alice" to "alice")
        on { getPeerInfo("$alice") } doReturn PeerInfo(
            id = "$alice", nickname = "alice", isConnected = true, isDirectConnection = true,
            noisePublicKey = noiseKey(alice), signingPublicKey = signingKey(alice), isVerifiedNickname = true,
            lastSeen = 0, hasVerifiedAnnouncement = true
        )
    }

    @After
    fun tearDown() = NoticeDraft.current.clear()

    /** Time is the test's, so notices expire as it advances. */
    private fun test(body: suspend TestScope.(NoticesViewModel) -> Unit) = runTest(UnconfinedTestDispatcher()) {
        val clock = { NOW_MS + currentTime }
        val memory = NoticeMemory({ null }, {}, clock)
        val viewModel = NoticesViewModel(
            posts = posts,
            board = MeshNoticeBoard({ mesh }, clock),
            authors = NoticeAuthors({ mesh }, { null }, memory),
            memory = memory,
            people = MutableStateFlow(Unit),
            blockListChanges = blockListVersion,
            blockedFingerprints = { blocked.toSet() },
            blockPerson = { blocked += it; blockListVersion.value++ },
            nickname = { "tester" },
            scope = backgroundScope,
            worker = UnconfinedTestDispatcher(testScheduler),
            clockMs = clock
        )
        backgroundScope.launch { viewModel.state.collect {} }
        body(viewModel)
    }

    @Test
    fun `the draft is posted with its lifetime and starts over`() = test { viewModel ->
        viewModel.draft.text = "Water at gate 3"
        viewModel.draft.lifetime = PostExpiry.HOURS_6
        viewModel.draft.isUrgent = true
        viewModel.post()

        val post = sent.single() as BoardPost
        assertEquals("Water at gate 3", post.content)
        assertEquals("tester", post.authorNickname)
        assertTrue(post.isUrgent)
        assertEquals((6 * HOUR_MS).toULong(), post.expiresAtMs - post.createdAtMs)
        assertEquals("", viewModel.draft.text)
        assertEquals(PostExpiry.HOURS_24, viewModel.draft.lifetime)
        assertFalse(viewModel.draft.isUrgent)
        assertNull(viewModel.error.value)
    }

    @Test
    fun `a notice that could not be posted comes back as it was`() = test { viewModel ->
        canSign = false
        viewModel.draft.text = "Water at gate 3"
        viewModel.draft.lifetime = PostExpiry.DAYS_7
        viewModel.draft.isUrgent = true
        viewModel.post()

        assertEquals("Water at gate 3", viewModel.draft.text)
        assertEquals(PostExpiry.DAYS_7, viewModel.draft.lifetime)
        assertTrue(viewModel.draft.isUrgent)
        assertEquals(R.string.place_feed_error_not_posted, viewModel.error.value)
    }

    @Test
    fun `seen notices stay on the page but are no longer new`() = test { viewModel ->
        posts.value = listOf(post(1), post(2))
        assertEquals(2, viewModel.state.value.new.size)

        viewModel.markSeen(viewModel.state.value.new)
        assertTrue(viewModel.state.value.new.isEmpty())
        assertEquals(2, viewModel.state.value.notices.size)

        posts.value += post(3)
        assertEquals(listOf("Notice 3"), viewModel.state.value.new.map { it.post.content })
    }

    @Test
    fun `a notice disappears when it expires`() = test { viewModel ->
        posts.value = listOf(post(1, expiresAtMs = NOW_MS + HOUR_MS), post(2))
        assertEquals(2, viewModel.state.value.notices.size)

        advanceTimeBy(HOUR_MS)
        runCurrent()
        assertEquals(listOf("Notice 2"), viewModel.state.value.notices.map { it.post.content })
    }

    @Test
    fun `hiding takes away one notice, blocking everything by its author`() = test { viewModel ->
        posts.value = listOf(post(1), post(2), post(3), post(4, author = 5))

        viewModel.hide(viewModel.state.value.notices.first { it.post.content == "Notice 1" })
        assertEquals(3, viewModel.state.value.notices.size)

        viewModel.block(viewModel.state.value.notices.first { it.post.content == "Notice 2" })
        assertEquals(setOf(fingerprint(alice)), blocked)
        assertEquals(listOf("Notice 4"), viewModel.state.value.notices.map { it.post.content })

        // Unblocked in settings.
        blocked.clear()
        blockListVersion.value++
        assertEquals(3, viewModel.state.value.notices.size)
    }

    @Test
    fun `our own notice can be deleted for everyone`() = test { viewModel ->
        posts.value = listOf(post(1, author = me))
        val own = viewModel.state.value.notices.single()
        assertTrue(own.isOwn)
        viewModel.delete(own)

        assertTrue((sent.single() as BoardTombstone).postID.contentEquals(own.post.postID))
    }
}
