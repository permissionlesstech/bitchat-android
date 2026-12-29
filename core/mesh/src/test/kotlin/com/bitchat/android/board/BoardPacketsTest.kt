package com.bitchat.android.board

import com.bitchat.android.util.toHexString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardPacketsTest {
    private val author = TestAuthor(1)

    @Test
    fun `a notice made by iOS is read, verified and encoded to the same bytes`() {
        val payload = hex(IOS_POST)

        val post = BoardWire.decode(payload) as BoardPost

        assertEquals("000102030405060708090a0b0c0d0e0f", post.postID.toHexString())
        assertTrue(post.isOnMeshBoard)
        assertEquals("Water at gate 3 💧", post.content)
        assertEquals("zoë", post.authorNickname)
        assertEquals(1_700_000_000_000uL, post.createdAtMs)
        assertEquals(1_700_086_400_000uL, post.expiresAtMs)
        assertTrue(post.isUrgent)
        assertTrue(post.hasValidSignature())
        assertArrayEquals(payload, post.encode())
    }

    @Test
    fun `a deletion made by iOS is read, verified and encoded to the same bytes`() {
        val payload = hex(IOS_TOMBSTONE)

        val tombstone = BoardWire.decode(payload) as BoardTombstone

        assertEquals("000102030405060708090a0b0c0d0e0f", tombstone.postID.toHexString())
        assertEquals(1_700_000_005_000uL, tombstone.deletedAtMs)
        assertTrue(tombstone.hasValidSignature())
        assertArrayEquals(payload, tombstone.encode())
    }

    @Test
    fun `changing any signed field breaks the signature`() {
        val post = author.post(1, content = "Bridge open", geohash = "u4pruydq")
        fun altered(
            geohash: String = post.geohash,
            content: String = post.content,
            key: ByteArray = post.authorSigningKey,
            nickname: String = post.authorNickname,
            createdAtMs: ULong = post.createdAtMs,
            expiresAtMs: ULong = post.expiresAtMs,
            flags: Byte = post.flags
        ) = BoardPost(post.postID, geohash, content, key, nickname, createdAtMs, expiresAtMs, flags, post.signature)

        assertTrue(altered().hasValidSignature())
        assertFalse(altered(geohash = "").hasValidSignature())
        assertFalse(altered(content = "Bridge shut").hasValidSignature())
        assertFalse(altered(key = TestAuthor(2).publicKey).hasValidSignature())
        assertFalse(altered(nickname = "someone").hasValidSignature())
        assertFalse(altered(createdAtMs = post.createdAtMs + 1u).hasValidSignature())
        assertFalse(altered(expiresAtMs = post.expiresAtMs + 1u).hasValidSignature())
        assertFalse(altered(flags = 1).hasValidSignature())
    }

    @Test
    fun `a signature for a notice is no signature for its deletion`() {
        val post = author.post(1)
        assertFalse(
            BoardTombstone(post.postID, post.authorSigningKey, post.createdAtMs, post.signature).hasValidSignature()
        )
    }

    @Test
    fun `unknown fields and a short remainder are skipped`() {
        val payload = author.post(1).encode()
        assertNotNull(BoardWire.decode(byteArrayOf(0x7f, 0, 2, 9, 9) + payload + byteArrayOf(0x01, 0x00)))
    }

    @Test
    fun `a payload cut off within a field is rejected`() {
        val payload = author.post(1).encode()
        assertNull(BoardWire.decode(payload.copyOf(payload.size - 1)))
        assertNull(BoardWire.decode(ByteArray(0)))
    }

    @Test
    fun `fields with impossible values are rejected`() {
        assertNotNull(BoardWire.decode(author.post(1, content = "a".repeat(512)).encode()))
        assertNull(BoardWire.decode(author.post(1, content = "a".repeat(513)).encode()))
        assertNull(BoardWire.decode(author.post(1, content = "").encode()))
        assertNotNull(BoardWire.decode(author.post(1, geohash = "u4pruydqqvj8").encode()))
        assertNull(BoardWire.decode(author.post(1, geohash = "u4pruydqqvj80").encode()))
        assertNull(BoardWire.decode(author.post(1, geohash = "ail").encode()))
        assertNotNull(BoardWire.decode(author.post(1, expiresAtMs = NOW_MS + 7 * DAY_MS).encode()))
        assertNull(BoardWire.decode(author.post(1, expiresAtMs = NOW_MS + 7 * DAY_MS + 1).encode()))
        assertNull(BoardWire.decode(author.post(1, expiresAtMs = NOW_MS).encode()))
    }

    @Test
    fun `fields of the wrong length, broken text and unknown kinds are rejected`() {
        val payload = author.post(1).encode()
        // A later field replaces an earlier one of the same type.
        assertNull("kind", BoardWire.decode(payload + byteArrayOf(0x01, 0, 1, 3)))
        assertNull("post ID", BoardWire.decode(payload + byteArrayOf(0x02, 0, 1, 0)))
        assertNull("content", BoardWire.decode(payload + byteArrayOf(0x04, 0, 1, 0xff.toByte())))
        assertNull("key", BoardWire.decode(payload + byteArrayOf(0x05, 0, 1, 0)))
        assertNull("created at", BoardWire.decode(payload + byteArrayOf(0x07, 0, 1, 0)))
        assertNull("flags", BoardWire.decode(payload + byteArrayOf(0x09, 0, 2, 0, 0)))
        assertNull("signature", BoardWire.decode(payload + byteArrayOf(0x0a, 0, 1, 0)))
    }

    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        // Written by iOS BoardPackets.swift with the synthetic private key 0x07 * 32.
        const val IOS_POST =
            "01000101020010000102030405060708090a0b0c0d0e0f03000004001457617465722061742067617465203320f09f92a7" +
                "050020ea4a6c63e29c520abef5507b132ec5f9954776aebebe7b92421eea691446d22c0600047a6fc3ab" +
                "0700080000018bcfe568000800080000018bd50bc4000900010" +
                "10a0040d86e373dca9a286f8000ecfede73c0fb53ec8efadaf0569f2e85928b7b0cafead361e44b30e667d67a2afb0953" +
                "80e4da73881decb3d9cfc367d0209d8c81080a"
        const val IOS_TOMBSTONE =
            "01000102020010000102030405060708090a0b0c0d0e0f" +
                "050020ea4a6c63e29c520abef5507b132ec5f9954776aebebe7b92421eea691446d22c0b00080000018bcfe57b88" +
                "0a004042bca825fd1f13fc0a3ed4d19635a75ededa069bb4a1c1fc661743c7179dc5e7d65b7e9104d9f149dca30d54fd" +
                "ac5ca35978745511b61cde8ec1f086e50af701"
    }
}
