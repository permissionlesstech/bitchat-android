package com.bitchat.android.services

import android.content.ContentValues
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Date
import java.util.UUID
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ConversationDatabaseTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private lateinit var database: ConversationDatabase
    private lateinit var storageCipher: InMemoryConversationStorageCipher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "conversation-test-${UUID.randomUUID()}.db"
        storageCipher = InMemoryConversationStorageCipher()
        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun `message fields read state and delivery status survive reopen`() {
        val message = BitchatMessage(
            id = "round-trip",
            sender = "alice",
            content = "photo path",
            type = BitchatMessageType.Image,
            timestamp = Date(123_456L),
            isRelay = true,
            originalSender = "alice-original",
            isPrivate = true,
            recipientNickname = "me",
            senderPeerID = "0123456789abcdef",
            mentions = listOf("me", "bob"),
            channel = "private",
            encryptedContent = byteArrayOf(1, 2, 3),
            isEncrypted = true,
            deliveryStatus = DeliveryStatus.Delivered("me", Date(123_999L)),
            senderNostrPubkey = "a".repeat(64)
        )

        database.upsertMessage(
            conversationID = "contact_alice",
            aliases = setOf("contact_alice", "0123456789abcdef"),
            displayName = "alice",
            message = message,
            isRead = false
        )
        database.setConversationRead("contact_alice", emptySet(), isRead = true)
        database.updateDeliveryStatus(
            message.id,
            DeliveryStatus.Read("me", Date(124_000L))
        )
        database.close()

        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)
        val restored = database.loadSnapshot()
        val restoredMessage = restored.chats.getValue("contact_alice").single()

        assertEquals(message.id, restoredMessage.id)
        assertEquals(message.sender, restoredMessage.sender)
        assertEquals(message.content, restoredMessage.content)
        assertEquals(message.type, restoredMessage.type)
        assertEquals(message.timestamp, restoredMessage.timestamp)
        assertEquals(message.mentions, restoredMessage.mentions)
        assertEquals(message.senderNostrPubkey, restoredMessage.senderNostrPubkey)
        assertArrayEquals(message.encryptedContent, restoredMessage.encryptedContent)
        assertEquals(
            DeliveryStatus.Read("me", Date(124_000L)),
            restoredMessage.deliveryStatus
        )
        assertTrue(database.loadUnreadMessageIDs().isEmpty())
        assertEquals(listOf(message.id), restored.arrivalOrder)
        assertEquals("alice", restored.displayNames.getValue("contact_alice"))
    }

    @Test
    fun `who a message is from survives a restart, whatever the names`() {
        val notice = BitchatMessage.appNotice("notice", isPrivate = true, senderPeerID = "contact_alice")
        val person = message("person", "system", 2L).copy(senderPeerID = "contact_alice")
        val mine = message("mine", "an earlier name", 3L).copy(author = MessageAuthor.Me)
        listOf(notice, person, mine).forEach {
            database.upsertMessage("contact_alice", setOf("contact_alice"), "alice", it, true)
        }

        assertEquals(
            listOf(MessageAuthor.App, MessageAuthor.Other, MessageAuthor.Me),
            restoredMessages().map { it.author }
        )
    }

    @Test
    fun `notices stored by an older version are recognised`() {
        val notice = BitchatMessage.appNotice("notice", isPrivate = true, senderPeerID = "contact_alice")
        val person = message("person", "system", 2L)
            .copy(senderPeerID = "contact_alice", recipientNickname = "me")
        listOf(notice, person).forEach {
            database.upsertMessage("contact_alice", setOf("contact_alice"), "alice", it, true)
            forgetAuthor(it.id)
        }

        assertEquals(listOf(true, false), restoredMessages().map { it.isAppNotice })
    }

    private fun restoredMessages(): List<BitchatMessage> {
        database.close()
        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)
        return database.loadSnapshot().chats.getValue("contact_alice")
    }

    /** Leaves the row as a version wrote it that did not store who a message is from. */
    private fun forgetAuthor(messageID: String) {
        val aad = "message:$messageID".toByteArray()
        val row = arrayOf(messageID)
        val payload = database.readableDatabase.query(
            "private_messages", arrayOf("payload_ciphertext"), "message_id = ?", row, null, null, null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            JSONObject(storageCipher.decrypt(cursor.getBlob(0), aad).toString(Charsets.UTF_8))
        }
        assertNotNull(payload.remove("author"))
        database.writableDatabase.update(
            "private_messages",
            ContentValues().apply {
                put("payload_ciphertext", storageCipher.encrypt(payload.toString().toByteArray(), aad))
            },
            "message_id = ?",
            row
        )
    }

    @Test
    fun `a message that learns its shared ID keeps its arrival position`() {
        listOf("first", "live", "last").forEachIndexed { index, id ->
            database.upsertMessage("contact_alice", setOf("contact_alice"), "alice", message(id, "alice", index.toLong()), false)
        }

        val result = database.replaceMessage(
            oldMessageID = "live",
            conversationID = "contact_alice",
            aliases = setOf("contact_alice"),
            displayName = "alice",
            message = message("media-shared", "alice", 1L),
            isRead = true
        )

        val restored = database.loadSnapshot()
        assertTrue(result.inserted)
        assertEquals(
            listOf("first", "media-shared", "last"),
            restored.chats.getValue("contact_alice").map { it.id }
        )
        assertEquals(setOf("first", "last"), database.loadUnreadMessageIDs()["contact_alice"])
    }

    @Test
    fun `reading a conversation covers aliases that were stored apart`() {
        database.upsertMessage("mesh-alias", setOf("mesh-alias"), "alice", message("first", "alice", 1L), false)
        database.upsertMessage("contact_alice", setOf("contact_alice"), "alice", message("second", "alice", 2L), false)
        database.upsertMessage("contact_bob", setOf("contact_bob"), "bob", message("other", "bob", 3L), false)

        database.setConversationRead("contact_alice", setOf("mesh-alias"), isRead = true)

        assertEquals(mapOf("contact_bob" to setOf("other")), database.loadUnreadMessageIDs())
    }

    @Test
    fun `aliases merge into one conversation and duplicate transport delivery stays unique`() {
        val first = message("first", "alice", 100L)
        val second = message("second", "alice", 200L)

        database.upsertMessage("mesh-alias", setOf("mesh-alias"), "alice", first, false)
        database.upsertMessage("nostr_alias", setOf("nostr_alias"), "alice", second, false)
        database.mergeAliases(
            targetConversationID = "contact_alice",
            aliases = setOf("mesh-alias", "nostr_alias", "contact_alice")
        )
        val duplicate = database.upsertMessage(
            "contact_alice",
            setOf("mesh-alias", "nostr_alias"),
            null,
            first,
            false
        )

        val restored = database.loadSnapshot()
        assertFalse(duplicate.inserted)
        assertEquals(setOf("contact_alice"), restored.chats.keys)
        assertEquals(listOf("first", "second"), restored.chats.getValue("contact_alice").map { it.id })
        assertEquals("alice", restored.displayNames.getValue("contact_alice"))
        assertEquals(mapOf("contact_alice" to setOf("first", "second")), database.loadUnreadMessageIDs())
    }

    @Test
    fun `conversation deletion cascades messages while a later message starts fresh`() {
        database.upsertMessage(
            "contact_alice",
            setOf("mesh-alias", "contact_alice"),
            "alice",
            message("old", "alice", 100L),
            false
        )

        database.deleteConversation(
            "contact_alice",
            setOf("mesh-alias", "contact_alice")
        )
        assertTrue(database.loadSnapshot().chats.isEmpty())

        database.close()
        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)
        database.upsertMessage(
            "contact_alice",
            setOf("mesh-alias", "contact_alice"),
            "alice",
            message("old", "alice", 100L),
            false
        )
        assertTrue(database.loadSnapshot().chats.isEmpty())

        database.upsertMessage(
            "contact_alice",
            setOf("mesh-alias", "contact_alice"),
            "alice",
            message("new", "alice", 200L),
            false
        )
        val restored = database.loadSnapshot()
        assertEquals(listOf("new"), restored.chats.getValue("contact_alice").map { it.id })
        assertEquals(mapOf("contact_alice" to setOf("new")), database.loadUnreadMessageIDs())
        assertTrue(restored.deletedMessageIDs.contains("old"))
    }

    @Test
    fun `per conversation retention keeps the newest bounded history`() {
        val total = ConversationDatabase.MAX_MESSAGES_PER_CONVERSATION + 5
        repeat(total) { index ->
            database.upsertMessage(
                conversationID = "contact_alice",
                aliases = setOf("contact_alice"),
                displayName = "alice",
                message = message("message-$index", "alice", index.toLong()),
                isRead = true
            )
        }

        val snapshot = database.loadSnapshot()
        val messages = snapshot.chats.getValue("contact_alice")
        assertEquals(ConversationDatabase.MAX_MESSAGES_PER_CONVERSATION, messages.size)
        assertEquals("message-5", messages.first().id)
        assertEquals("message-${total - 1}", messages.last().id)
        assertEquals(
            (0 until 5).mapTo(mutableSetOf()) { "message-$it" },
            snapshot.deletedMessageIDs
        )
    }

    @Test
    fun `global retention is hard bounded when every conversation has one message`() {
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 3,
            maxPayloadBytes = Long.MAX_VALUE,
            storageCipher = storageCipher
        )
        repeat(4) { index ->
            database.upsertMessage(
                conversationID = "peer-$index",
                aliases = setOf("peer-$index"),
                displayName = "peer $index",
                message = message("single-$index", "peer $index", index.toLong()),
                isRead = true
            )
        }

        database.pruneToRetentionLimits()

        val snapshot = database.loadSnapshot()
        assertEquals(3, snapshot.chats.values.sumOf { it.size })
        assertFalse(snapshot.chats.containsKey("peer-0"))
        assertTrue(snapshot.deletedMessageIDs.contains("single-0"))
    }

    @Test
    fun `initial snapshot decrypts only latest row`() {
        repeat(3) { index ->
            database.upsertMessage(
                conversationID = "contact_alice",
                aliases = setOf("contact_alice"),
                displayName = "alice",
                message = message("summary-$index", "alice", index.toLong()),
                isRead = index == 2
            )
        }

        val initial = database.loadInitialSnapshot()

        assertEquals(listOf("summary-2"), initial.chats.getValue("contact_alice").map { it.id })
        assertEquals(
            mapOf("contact_alice" to setOf("summary-0", "summary-1")),
            database.loadUnreadMessageIDs()
        )
        assertEquals(3, database.loadConversation("contact_alice").arrivalOrder.size)
    }

    @Test
    fun `nickname metadata updates without requiring a new message`() {
        database.upsertMessage(
            conversationID = "mesh-alias",
            aliases = setOf("mesh-alias"),
            displayName = "Alice Old",
            message = message("rename-message", "Alice Old", 1L),
            isRead = true
        )

        database.updateConversationIdentity(
            conversationID = "contact_alice",
            aliases = setOf("mesh-alias", "contact_alice"),
            displayName = "Alice New"
        )
        database.close()
        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)

        val restored = database.loadInitialSnapshot()

        assertEquals(setOf("contact_alice"), restored.chats.keys)
        assertEquals("Alice New", restored.displayNames.getValue("contact_alice"))
        assertEquals("Alice Old", restored.chats.getValue("contact_alice").single().sender)
    }

    @Test
    fun `sensitive message and display fields are encrypted and legacy columns are scrubbed`() {
        val secret = "unique-secret-${UUID.randomUUID()}"
        database.upsertMessage(
            conversationID = "contact_alice",
            aliases = setOf("contact_alice"),
            displayName = "display-$secret",
            message = BitchatMessage(
                id = "encrypted-row",
                sender = "sender-$secret",
                content = "content-$secret",
                timestamp = Date(42L),
                isPrivate = true,
                recipientNickname = "recipient-$secret"
            ),
            isRead = false
        )

        database.readableDatabase.query(
            "private_messages",
            arrayOf("sender", "content", "recipient_nickname", "payload_ciphertext"),
            "message_id = ?",
            arrayOf("encrypted-row"),
            null,
            null,
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("", cursor.getString(0))
            assertEquals("", cursor.getString(1))
            assertNull(cursor.getString(2))
            val envelope = cursor.getBlob(3)
            assertFalse(envelope.toString(Charsets.ISO_8859_1).contains(secret))
            val plaintext = storageCipher.decrypt(
                envelope,
                "message:encrypted-row".toByteArray()
            ).toString(Charsets.UTF_8)
            assertTrue(plaintext.contains(secret))
        }
        database.readableDatabase.query(
            "conversations",
            arrayOf("display_name", "display_name_ciphertext"),
            "conversation_id = ?",
            arrayOf("contact_alice"),
            null,
            null,
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertNull(cursor.getString(0))
            assertNotNull(cursor.getBlob(1))
        }
    }

    @Test
    fun `media byte retention reports only orphaned app-owned attachments`() {
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 10,
            maxPayloadBytes = Long.MAX_VALUE,
            maxMediaBytes = 4,
            storageCipher = storageCipher
        )
        val first = File(context.filesDir, "conversation-first-${UUID.randomUUID()}.bin")
            .apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val second = File(context.filesDir, "conversation-second-${UUID.randomUUID()}.bin")
            .apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        try {
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("media-1", "alice", 1L).copy(
                    type = BitchatMessageType.File,
                    content = first.absolutePath
                ),
                true
            )
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("media-2", "alice", 2L).copy(
                    type = BitchatMessageType.File,
                    content = second.absolutePath
                ),
                true
            )

            val orphaned = database.pruneToRetentionLimits()

            assertEquals(setOf(first.canonicalPath), orphaned)
            assertEquals(listOf("media-2"), database.loadSnapshot().arrivalOrder)
        } finally {
            first.delete()
            second.delete()
        }
    }

    @Test
    fun `downloading media enforces the media byte limit right away`() {
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 10,
            maxPayloadBytes = Long.MAX_VALUE,
            maxMediaBytes = 4,
            storageCipher = storageCipher
        )
        val first = File(context.filesDir, "download-first-${UUID.randomUUID()}.bin")
            .apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val second = File(context.filesDir, "download-second-${UUID.randomUUID()}.bin")
            .apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
        try {
            // Not-yet-downloaded media references take no media bytes.
            val firstMessage = message("remote-1", "alice", 1L).copy(
                type = BitchatMessageType.Image,
                content = "[bitchat-media:v1:reference]"
            )
            val secondMessage = message("remote-2", "alice", 2L).copy(
                type = BitchatMessageType.Image,
                content = "[bitchat-media:v1:reference]"
            )
            listOf(firstMessage, secondMessage).forEach { msg ->
                database.upsertMessage(
                    "contact_alice",
                    setOf("contact_alice"),
                    "alice",
                    msg,
                    true
                )
            }

            val firstDownload = database.replaceMessageContent(firstMessage, first.absolutePath)
            val secondDownload = database.replaceMessageContent(secondMessage, second.absolutePath)

            assertTrue(firstDownload.replaced)
            assertTrue(firstDownload.orphanedMediaPaths.isEmpty())
            assertTrue(secondDownload.replaced)
            assertEquals(setOf(first.canonicalPath), secondDownload.orphanedMediaPaths)
            assertEquals(listOf("remote-2"), database.loadSnapshot().arrivalOrder)
        } finally {
            first.delete()
            second.delete()
        }
    }

    @Test
    fun `shared attachment path is counted once and retained while referenced`() {
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 10,
            maxPayloadBytes = Long.MAX_VALUE,
            maxMediaBytes = 4,
            storageCipher = storageCipher
        )
        val shared = File(context.filesDir, "conversation-shared-${UUID.randomUUID()}.bin")
            .apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        try {
            repeat(2) { index ->
                database.upsertMessage(
                    "contact_alice",
                    setOf("contact_alice"),
                    "alice",
                    message("shared-$index", "alice", index.toLong()).copy(
                        type = BitchatMessageType.File,
                        content = shared.absolutePath
                    ),
                    true
                )
            }

            assertTrue(database.pruneToRetentionLimits().isEmpty())
            assertEquals(2, database.loadSnapshot().arrivalOrder.size)
        } finally {
            shared.delete()
        }
    }

    @Test
    fun `panic clear rotates the storage key before erasing rows`() {
        database.upsertMessage(
            "contact_alice",
            setOf("contact_alice"),
            "alice",
            message("before-panic", "alice", 1L),
            true
        )
        val envelope = database.readableDatabase.query(
            "private_messages",
            arrayOf("payload_ciphertext"),
            "message_id = ?",
            arrayOf("before-panic"),
            null,
            null,
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getBlob(0)
        }

        database.clearAll()

        assertTrue(database.loadSnapshot().chats.isEmpty())
        assertThrows(Exception::class.java) {
            storageCipher.decrypt(envelope, "message:before-panic".toByteArray())
        }
    }

    @Test
    fun `destroy storage deletes database files so history cannot reload`() {
        database.upsertMessage(
            "contact_alice",
            setOf("contact_alice"),
            "alice",
            message("survives-failure", "alice", 1L),
            true
        )
        assertTrue(context.databaseList().contains(databaseName))

        database.destroyStorage()

        assertFalse(context.databaseList().contains(databaseName))
    }

    @Test
    fun `a version four database gains the list of files kept for an undo`() {
        database.upsertMessage(
            "contact_alice", setOf("contact_alice"), "alice", message("kept", "alice", 1L), true
        )
        database.writableDatabase.apply {
            execSQL("DROP TABLE pending_media_deletions")
            version = 4
        }
        database.close()

        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)

        assertEquals(listOf("kept"), database.loadSnapshot().arrivalOrder)
        assertTrue(database.pendingMediaDeletions(deletionID = null).isEmpty())
    }

    @Test
    fun `version one plaintext database migrates without losing history`() {
        database.close()
        context.deleteDatabase(databaseName)
        createVersionOneDatabase(
            conversationID = "legacy-contact",
            messageID = "legacy-message",
            sender = "legacy-alice",
            content = "legacy-content"
        )

        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)
        val restored = database.loadSnapshot()

        assertEquals("legacy-content", restored.chats.getValue("legacy-contact").single().content)
        database.readableDatabase.query(
            "private_messages",
            arrayOf("sender", "content", "payload_ciphertext", "received_at"),
            "message_id = ?",
            arrayOf("legacy-message"),
            null,
            null,
            null
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("", cursor.getString(0))
            assertEquals("", cursor.getString(1))
            assertNotNull(cursor.getBlob(2))
            assertEquals(123L, cursor.getLong(3))
        }
    }

    private fun createVersionOneDatabase(
        conversationID: String,
        messageID: String,
        sender: String,
        content: String
    ) {
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL(
                """
                CREATE TABLE conversations (
                    conversation_id TEXT COLLATE NOCASE PRIMARY KEY NOT NULL,
                    display_name TEXT,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE conversation_aliases (
                    alias TEXT COLLATE NOCASE PRIMARY KEY NOT NULL,
                    conversation_id TEXT COLLATE NOCASE NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE private_messages (
                    arrival_sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                    message_id TEXT UNIQUE NOT NULL,
                    conversation_id TEXT COLLATE NOCASE NOT NULL,
                    sender TEXT NOT NULL,
                    content TEXT NOT NULL,
                    message_type INTEGER NOT NULL,
                    sent_at INTEGER NOT NULL,
                    is_relay INTEGER NOT NULL,
                    original_sender TEXT,
                    is_private INTEGER NOT NULL,
                    recipient_nickname TEXT,
                    sender_peer_id TEXT,
                    mentions_json TEXT,
                    channel_name TEXT,
                    encrypted_content BLOB,
                    is_encrypted INTEGER NOT NULL,
                    delivery_type INTEGER NOT NULL,
                    delivery_text TEXT,
                    delivery_at INTEGER,
                    delivery_reached INTEGER,
                    delivery_total INTEGER,
                    sender_nostr_pubkey TEXT,
                    is_read INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE TABLE deleted_private_messages (" +
                    "message_id TEXT PRIMARY KEY NOT NULL, deleted_at INTEGER NOT NULL)"
            )
            db.insertOrThrow(
                "conversations",
                null,
                ContentValues().apply {
                    put("conversation_id", conversationID)
                    put("display_name", sender)
                    put("created_at", 1L)
                    put("updated_at", 1L)
                }
            )
            db.insertOrThrow(
                "conversation_aliases",
                null,
                ContentValues().apply {
                    put("alias", conversationID)
                    put("conversation_id", conversationID)
                }
            )
            db.insertOrThrow(
                "private_messages",
                null,
                ContentValues().apply {
                    put("message_id", messageID)
                    put("conversation_id", conversationID)
                    put("sender", sender)
                    put("content", content)
                    put("message_type", BitchatMessageType.Message.ordinal)
                    put("sent_at", 123L)
                    put("is_relay", 0)
                    put("is_private", 1)
                    put("is_encrypted", 0)
                    put("delivery_type", 2)
                    put("is_read", 0)
                }
            )
            db.version = 1
        }
    }

    @Test
    fun `cross conversation message ID collision in upsert does not merge aliases or mark read`() {
        database.upsertMessage("group_victim", setOf("group_victim"), "Team", message("victim-1", "alice", 100L), isRead = false)
        database.upsertMessage("group_victim", setOf("group_victim"), "Team", message("victim-2", "alice", 101L), isRead = false)

        val collision = database.upsertMessage(
            conversationID = "nostr_mallory",
            aliases = setOf("nostr_mallory"),
            displayName = "mallory",
            message = message("victim-1", "mallory", 200L),
            isRead = true
        )
        database.deleteConversation("nostr_mallory", setOf("nostr_mallory"))

        val snapshot = database.loadSnapshot()
        assertFalse(collision.inserted)
        assertEquals(setOf("group_victim"), snapshot.chats.keys)
        assertEquals(listOf("victim-1", "victim-2"), snapshot.chats.getValue("group_victim").map { it.id })
        assertEquals(mapOf("group_victim" to setOf("victim-1", "victim-2")), database.loadUnreadMessageIDs())
    }

    @Test
    fun `replaceMessage with message ID from another conversation does not merge or drop live row`() {
        database.upsertMessage("group_victim", setOf("group_victim"), "Team", message("victim-1", "alice", 100L), isRead = false)
        database.upsertMessage("group_mallory", setOf("group_mallory"), "Mallory", message("live-1", "mallory", 150L), isRead = false)

        val result = database.replaceMessage(
            oldMessageID = "live-1",
            conversationID = "group_mallory",
            aliases = setOf("group_mallory"),
            displayName = "Mallory",
            message = message("victim-1", "mallory", 200L),
            isRead = true
        )

        val snapshot = database.loadSnapshot()
        assertFalse(result.inserted)
        assertEquals(setOf("group_victim", "group_mallory"), snapshot.chats.keys)
        assertEquals(listOf("victim-1"), snapshot.chats.getValue("group_victim").map { it.id })
        assertEquals(listOf("live-1"), snapshot.chats.getValue("group_mallory").map { it.id })
        assertEquals(
            mapOf("group_victim" to setOf("victim-1"), "group_mallory" to setOf("live-1")),
            database.loadUnreadMessageIDs()
        )
    }

    @Test
    fun `rekeyConversation migrates messages, unread state, and encrypted display name while vacating old alias`() {
        val oldID = "nostr_aabbccdd11223344"
        val newID = "nostr_geo_u4pruy_" + "aabbccdd11223344".repeat(4)
        database.upsertMessage(oldID, setOf(oldID), "GeoAlice", message("geo-1", "GeoAlice", 100L), isRead = false)
        database.upsertMessage(oldID, setOf(oldID), "GeoAlice", message("geo-2", "GeoAlice", 200L), isRead = true)

        database.rekeyConversation(oldID, newID)

        val snapshot = database.loadSnapshot()
        assertEquals(setOf(newID), snapshot.chats.keys)
        assertEquals(listOf("geo-1", "geo-2"), snapshot.chats.getValue(newID).map { it.id })
        assertEquals("GeoAlice", snapshot.displayNames[newID])
        assertEquals(mapOf(newID to setOf("geo-1")), database.loadUnreadMessageIDs())

        // Old nostr_<16hex> alias was vacated so an unrelated account DM never merges into newID.
        database.upsertMessage(oldID, setOf(oldID), "AccountBob", message("acct-1", "AccountBob", 300L), isRead = false)
        val after = database.loadSnapshot()
        assertEquals(setOf(newID, oldID), after.chats.keys)
        assertEquals(listOf("geo-1", "geo-2"), after.chats.getValue(newID).map { it.id })
        assertEquals(listOf("acct-1"), after.chats.getValue(oldID).map { it.id })
    }

    @Test
    fun `stale short nostr alias for contact is retired and non-contact ops cannot absorb or delete contact`() {
        val contactID = "contact_" + "ab".repeat(32)
        val shortAlias = "nostr_1122334455667788"
        val fullAlias = "nostr_" + "1122334455667788".repeat(4)
        database.upsertMessage(
            contactID,
            setOf(contactID, shortAlias, fullAlias),
            "SavedAlice",
            message("contact-1", "SavedAlice", 100L),
            isRead = false
        )

        // Even before startup retirement, deleting or writing shortAlias cannot delete or absorb contactID.
        database.deleteConversation(shortAlias, setOf(shortAlias))
        val afterDelete = database.loadSnapshot()
        assertEquals(setOf(contactID), afterDelete.chats.keys)
        assertEquals(listOf("contact-1"), afterDelete.chats.getValue(contactID).map { it.id })

        database.upsertMessage(
            shortAlias,
            setOf(shortAlias),
            null,
            message("stranger-1", "Stranger", 200L),
            isRead = false
        )
        val afterUpsert = database.loadSnapshot()
        assertEquals(setOf(contactID, shortAlias), afterUpsert.chats.keys)
        assertEquals(listOf("contact-1"), afterUpsert.chats.getValue(contactID).map { it.id })
        assertEquals("SavedAlice", afterUpsert.displayNames[contactID])
        assertEquals(null, afterUpsert.displayNames[shortAlias])

        // Startup retirement removes unverified short nostr_<16hex> -> contact_<fp> alias rows while keeping nostr_<64hex>.
        database.deleteConversation(shortAlias, setOf(shortAlias))
        database.mergeAliases(contactID, setOf(shortAlias))
        assertEquals(1, database.retireUnverifiedShortNostrAliases { _, _ -> false })
        assertEquals(0, database.retireUnverifiedShortNostrAliases { _, _ -> false })
    }

    private fun message(id: String, sender: String, timestamp: Long) = BitchatMessage(
        id = id,
        sender = sender,
        content = "hello-$id",
        timestamp = Date(timestamp),
        isPrivate = true,
        senderPeerID = "0123456789abcdef"
    )
}
