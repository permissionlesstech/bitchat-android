package com.bitchat.android.board

import com.bitchat.android.mesh.MeshService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class MeshNoticeBoardTest {
    private val me = TestAuthor(1)
    private val sent = mutableListOf<BoardWire>()
    private val mesh = mock<MeshService> {
        on { getSigningPublicKey() } doReturn me.publicKey
        on { signData(any()) } doAnswer { me.sign(it.getArgument(0)) }
        on { sendBoardPayload(any()) } doAnswer { sent.add(BoardWire.decode(it.getArgument(0))!!) }
    }
    private val board = MeshNoticeBoard({ mesh }, { NOW_MS })

    @Test
    fun `a notice is signed and goes to the mesh board`() {
        assertTrue(board.post("  Water at gate 3 \n", "tester", DAY_MS, isUrgent = true))

        val post = sent.single() as BoardPost
        assertTrue(post.hasValidSignature())
        assertTrue(post.isOnMeshBoard)
        assertTrue(post.isUrgent)
        assertTrue(board.isOwn(post))
        assertEquals("Water at gate 3", post.content)
        assertEquals("tester", post.authorNickname)
        assertEquals((NOW_MS + DAY_MS).toULong(), post.expiresAtMs)
    }

    @Test
    fun `empty, oversized and overlong notices are not sent`() {
        assertFalse(board.post("  ", "tester", DAY_MS, isUrgent = false))
        assertFalse(board.post("é".repeat(257), "tester", DAY_MS, isUrgent = false))
        assertFalse(board.post("Hello", "tester", 7 * DAY_MS + 1, isUrgent = false))
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a long nickname is cut between characters`() {
        board.post("Hello", "a" + "💧".repeat(20), DAY_MS, isUrgent = false)

        assertEquals("a" + "💧".repeat(15), (sent.single() as BoardPost).authorNickname)
    }

    @Test
    fun `texts do not start with a byte order mark, which iOS would drop`() {
        board.post("\uFEFF \uFEFFHello", "\uFEFF\uFEFFtester", DAY_MS, isUrgent = false)
        assertFalse(board.post("\uFEFF", "tester", DAY_MS, isUrgent = false))

        val post = sent.single() as BoardPost
        assertEquals("Hello", post.content)
        assertEquals("tester", post.authorNickname)
        assertTrue(post.hasValidSignature())
    }

    @Test
    fun `only our own notices can be deleted`() {
        assertFalse(board.delete(TestAuthor(2).post(1)))
        assertTrue(sent.isEmpty())

        assertTrue(board.delete(me.post(1)))
        val tombstone = sent.single() as BoardTombstone
        assertTrue(tombstone.hasValidSignature())
        assertTrue(tombstone.postID.contentEquals(postID(1)))
    }
}
