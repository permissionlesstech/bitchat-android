package com.bitchat.android.sync

import com.bitchat.android.protocol.MessageType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTypeFlagsTest {

    @Test
    fun `all sync type flag constants preserve expected bit indices including bit 10 group message`() {
        assertArrayEquals(byteArrayOf(0x01), SyncTypeFlags.ANNOUNCE.encoded())
        assertArrayEquals(byteArrayOf(0x02), SyncTypeFlags.MESSAGE.encoded())
        assertArrayEquals(byteArrayOf(0x20), SyncTypeFlags.FRAGMENT.encoded())
        assertArrayEquals(byteArrayOf(0x80.toByte()), SyncTypeFlags.FILE_TRANSFER.encoded())
        assertArrayEquals(byteArrayOf(0x03), SyncTypeFlags.PUBLIC_MESSAGES.encoded())
        assertArrayEquals(byteArrayOf(0xA0.toByte()), SyncTypeFlags.FRAGMENTS_AND_FILES.encoded())
        assertArrayEquals(byteArrayOf(0x00, 0x04), SyncTypeFlags.GROUP_MESSAGE.encoded())

        val combined = SyncTypeFlags.PUBLIC_MESSAGES.union(SyncTypeFlags.GROUP_MESSAGE)
        assertArrayEquals(byteArrayOf(0x03, 0x04), combined.encoded())
        assertTrue(combined.contains(MessageType.ANNOUNCE))
        assertTrue(combined.contains(MessageType.MESSAGE))
        assertTrue(combined.contains(MessageType.GROUP_MESSAGE))
        assertFalse(combined.contains(MessageType.FRAGMENT))
        assertFalse(combined.contains(MessageType.FILE_TRANSFER))
    }

    @Test
    fun `fragments and files flag round trips cleanly`() {
        val decoded = SyncTypeFlags.decode(SyncTypeFlags.FRAGMENTS_AND_FILES.encoded()!!)!!
        assertTrue(decoded.contains(MessageType.FRAGMENT))
        assertTrue(decoded.contains(MessageType.FILE_TRANSFER))
        assertFalse(decoded.contains(MessageType.MESSAGE))
        assertFalse(decoded.contains(MessageType.ANNOUNCE))
        assertFalse(decoded.contains(MessageType.GROUP_MESSAGE))
    }

    @Test
    fun `isSyncableFragmentOriginalType allows only public syncable types and rejects ephemeral carriers`() {
        assertTrue(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.ANNOUNCE))
        assertTrue(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.MESSAGE))
        assertTrue(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.FILE_TRANSFER))
        assertTrue(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.GROUP_MESSAGE))

        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.NOSTR_CARRIER))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.VOICE_FRAME))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.CASHU_REQUEST))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.CASHU_CANCEL))
        assertTrue(SyncTypeFlags.of(MessageType.CASHU_REQUEST, MessageType.CASHU_CANCEL).encoded() == null)
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.FRAGMENT))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.LEAVE))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.REQUEST_SYNC))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.NOISE_HANDSHAKE))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(MessageType.NOISE_ENCRYPTED))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(0xFFu))
        assertFalse(SyncTypeFlags.isSyncableFragmentOriginalType(0x00u))
    }
}
