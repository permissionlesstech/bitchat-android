package com.bitchat.android.services

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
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
    private val trust = FakeTrust()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "conversation-test-${UUID.randomUUID()}.db"
        storageCipher = InMemoryConversationStorageCipher()
        database = ConversationDatabase(
            context, databaseName, storageCipher = storageCipher, trust = trust
        )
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
            listOf("remote-1" to 1L, "remote-2" to 2L).forEach { (id, time) ->
                database.upsertMessage(
                    "contact_alice",
                    setOf("contact_alice"),
                    "alice",
                    message(id, "alice", time).copy(
                        type = BitchatMessageType.Image,
                        content = "[bitchat-media:v1:reference]"
                    ),
                    true
                )
            }

            val firstDownload = database.replaceMessageContent("remote-1", first.absolutePath)
            val secondDownload = database.replaceMessageContent("remote-2", second.absolutePath)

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
            dropStrangerColumns()
            execSQL("DROP TABLE pending_media_deletions")
            version = 4
        }
        database.close()

        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)

        assertEquals(listOf("kept"), database.loadSnapshot().arrivalOrder)
        assertTrue(database.pendingMediaDeletions(deletionID = null).isEmpty())
    }

    @Test
    fun `upgrading protects the conversations opened so far`() {
        database.upsertMessage("opened", setOf("opened"), "a", message("read", "a", 1L), true)
        database.upsertMessage("unopened", setOf("unopened"), "b", message("new", "b", 2L), false)
        database.writableDatabase.apply {
            dropStrangerColumns()
            version = 6
        }
        database.close()

        database = ConversationDatabase(context, databaseName, storageCipher = storageCipher)

        assertEquals(listOf("read", "new"), database.loadSnapshot().arrivalOrder)
        assertEquals(setOf("opened"), database.writtenTo())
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
    fun `unread DM flood from strangers does not wipe read history`() {
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 10,
            maxPayloadBytes = Long.MAX_VALUE,
            storageCipher = storageCipher
        )
        repeat(4) { index ->
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("alice-$index", "alice", index.toLong()),
                isRead = true
            )
        }
        repeat(2) { index ->
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("alice-unread-$index", "alice", 10L + index),
                isRead = false
            )
        }
        repeat(15) { index ->
            database.upsertMessage(
                "stranger-$index",
                setOf("stranger-$index"),
                "stranger $index",
                message("spam-$index", "stranger $index", 100L + index),
                isRead = false
            )
        }

        database.pruneToRetentionLimits()

        val snapshot = database.loadSnapshot()
        assertEquals(
            listOf("alice-0", "alice-1", "alice-2", "alice-3", "alice-unread-0", "alice-unread-1"),
            snapshot.chats.getValue("contact_alice").map { it.id }
        )
        assertTrue(snapshot.chats.values.sumOf { it.size } <= 10)
    }

    @Test
    fun `unread payload flood evicts unread spam while single new unread DM survives`() {
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 10,
            maxPayloadBytes = 4_000L,
            storageCipher = storageCipher
        )
        repeat(4) { index ->
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("alice-$index", "alice", index.toLong()),
                isRead = true
            )
        }
        repeat(4) { index ->
            database.upsertMessage(
                "stranger-$index",
                setOf("stranger-$index"),
                "stranger",
                message("big-spam-$index", "stranger", 100L + index).copy(content = "x".repeat(1_200)),
                isRead = false
            )
        }

        database.pruneToRetentionLimits()

        val afterFlood = database.loadSnapshot()
        assertEquals(
            (0 until 4).map { "alice-$it" },
            afterFlood.chats.getValue("contact_alice").map { it.id }
        )
        assertFalse(afterFlood.chats.containsKey("stranger-0"))

        // A single new unread DM within the unread budget survives when read history is at the cap.
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 8,
            maxPayloadBytes = Long.MAX_VALUE,
            storageCipher = storageCipher
        )
        repeat(8) { index ->
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("read-$index", "alice", index.toLong()),
                isRead = true
            )
        }
        database.upsertMessage(
            "contact_bob",
            setOf("contact_bob"),
            "bob",
            message("bob-new", "bob", 99L),
            isRead = false
        )

        database.pruneToRetentionLimits()

        val afterNewDm = database.loadSnapshot()
        assertEquals(listOf("bob-new"), afterNewDm.chats.getValue("contact_bob").map { it.id })
        assertEquals(8, afterNewDm.chats.values.sumOf { it.size })
    }

    @Test
    fun `unread media budget evicts unread media without touching text DMs or shared read media`() {
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 20,
            maxPayloadBytes = Long.MAX_VALUE,
            maxMediaBytes = 12L,
            storageCipher = storageCipher
        )
        val readPhoto = File(context.filesDir, "unread-budget-read-${UUID.randomUUID()}.bin")
            .apply { writeBytes(ByteArray(8) { 1 }) }
        val unreadPhoto = File(context.filesDir, "unread-budget-unread-${UUID.randomUUID()}.bin")
            .apply { writeBytes(ByteArray(6) { 2 }) }
        val oldReadPhoto = File(context.filesDir, "unread-budget-old-${UUID.randomUUID()}.bin")
            .apply { writeBytes(ByteArray(4) { 3 }) }
        try {
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("alice-read-photo", "alice", 1L).copy(
                    type = BitchatMessageType.Image,
                    content = readPhoto.absolutePath
                ),
                isRead = true
            )
            database.upsertMessage(
                "stranger_text",
                setOf("stranger_text"),
                "stranger",
                message("stranger-text-1", "stranger", 2L),
                isRead = false
            )
            database.upsertMessage(
                "stranger_shared_first",
                setOf("stranger_shared_first"),
                "stranger shared",
                message("stranger-shared-first", "stranger shared", 3L).copy(
                    type = BitchatMessageType.Image,
                    content = readPhoto.absolutePath
                ),
                isRead = false
            )
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("alice-unread-photo", "alice", 4L).copy(
                    type = BitchatMessageType.Image,
                    content = unreadPhoto.absolutePath
                ),
                isRead = false
            )

            val orphaned = database.pruneToRetentionLimits()
            val afterMediaFlood = database.loadSnapshot()
            assertEquals(setOf(unreadPhoto.canonicalPath), orphaned)
            assertEquals(
                listOf("alice-read-photo"),
                afterMediaFlood.chats.getValue("contact_alice").map { it.id }
            )
            assertEquals(
                listOf("stranger-text-1"),
                afterMediaFlood.chats.getValue("stranger_text").map { it.id }
            )
            assertEquals(
                listOf("stranger-shared-first"),
                afterMediaFlood.chats.getValue("stranger_shared_first").map { it.id }
            )

            // An attachment already referenced by a read message does not count against the unread media budget.
            database.close()
            context.deleteDatabase(databaseName)
            database = ConversationDatabase(
                context = context,
                databaseName = databaseName,
                maxMessagesPerConversation = 10,
                maxMessagesTotal = 20,
                maxPayloadBytes = Long.MAX_VALUE,
                maxMediaBytes = 10L,
                storageCipher = storageCipher
            )
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("alice-old-photo", "alice", 1L).copy(
                    type = BitchatMessageType.Image,
                    content = oldReadPhoto.absolutePath
                ),
                isRead = true
            )
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("alice-shared-photo", "alice", 2L).copy(
                    type = BitchatMessageType.Image,
                    content = readPhoto.absolutePath
                ),
                isRead = true
            )
            database.upsertMessage(
                "stranger_shared",
                setOf("stranger_shared"),
                "stranger",
                message("stranger-shared-photo", "stranger", 3L).copy(
                    type = BitchatMessageType.Image,
                    content = readPhoto.absolutePath
                ),
                isRead = false
            )

            val sharedOrphaned = database.pruneToRetentionLimits()
            val afterShared = database.loadSnapshot()
            assertEquals(setOf(oldReadPhoto.canonicalPath), sharedOrphaned)
            assertEquals(
                listOf("alice-shared-photo"),
                afterShared.chats.getValue("contact_alice").map { it.id }
            )
            assertEquals(
                listOf("stranger-shared-photo"),
                afterShared.chats.getValue("stranger_shared").map { it.id }
            )
        } finally {
            readPhoto.delete()
            unreadPhoto.delete()
            oldReadPhoto.delete()
        }
    }

    @Test
    fun `unread eviction drops older unread messages before latest and keeps one unread under small cap`() {
        database.close()
        context.deleteDatabase(databaseName)
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = 10,
            maxMessagesTotal = 6,
            maxPayloadBytes = Long.MAX_VALUE,
            storageCipher = storageCipher
        )
        repeat(4) { index ->
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("alice-$index", "alice", index.toLong()),
                isRead = true
            )
        }
        database.upsertMessage(
            "stranger_single",
            setOf("stranger_single"),
            "single",
            message("single-0", "single", 10L),
            isRead = false
        )
        repeat(3) { index ->
            database.upsertMessage(
                "stranger_multi",
                setOf("stranger_multi"),
                "multi",
                message("multi-$index", "multi", 20L + index),
                isRead = false
            )
        }

        database.pruneToRetentionLimits()

        val afterMulti = database.loadSnapshot()
        assertEquals(
            listOf("alice-0", "alice-1", "alice-2", "alice-3"),
            afterMulti.chats.getValue("contact_alice").map { it.id }
        )
        assertEquals(listOf("single-0"), afterMulti.chats.getValue("stranger_single").map { it.id })
        assertEquals(listOf("multi-2"), afterMulti.chats.getValue("stranger_multi").map { it.id })

        // Positive caps smaller than 4 still allow one unread DM to survive.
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
        repeat(3) { index ->
            database.upsertMessage(
                "contact_alice",
                setOf("contact_alice"),
                "alice",
                message("read-$index", "alice", index.toLong()),
                isRead = true
            )
        }
        database.upsertMessage(
            "contact_bob",
            setOf("contact_bob"),
            "bob",
            message("bob-new", "bob", 99L),
            isRead = false
        )

        database.pruneToRetentionLimits()

        val afterSmallCap = database.loadSnapshot()
        assertEquals(listOf("read-1", "read-2"), afterSmallCap.chats.getValue("contact_alice").map { it.id })
        assertEquals(listOf("bob-new"), afterSmallCap.chats.getValue("contact_bob").map { it.id })
    }

    @Test
    fun `a flood in one chat keeps what was read there`() {
        reopen(maxPerConversation = 10, maxTotal = 1_000)
        add("contact_alice", (0 until 8).map { "read-$it" }, isRead = true)
        add("contact_alice", (0 until 40).map { "unread-$it" }, isRead = false)

        assertEquals(
            (3 until 8).map { "read-$it" } + (35 until 40).map { "unread-$it" },
            database.loadSnapshot().chats.getValue("contact_alice").map { it.id }
        )
    }

    @Test
    fun `opened messages of strangers do not push out the people we wrote to`() {
        reopen(maxTotal = 12)
        add("friend", listOf("own-0") + (1 until 8).map { "friend-$it" }, isRead = true)
        repeat(8) { add("stranger-$it", listOf("spam-$it"), isRead = true) }

        database.pruneToRetentionLimits()

        val chats = database.loadSnapshot().chats
        assertEquals(8, chats.getValue("friend").size)
        assertEquals((4 until 8).map { "stranger-$it" }.toSet(), chats.keys - "friend")
    }

    @Test
    fun `strangers within their share lose nothing to older messages of friends`() {
        reopen(maxTotal = 12)
        add("friend", listOf("own-0") + (1 until 11).map { "friend-$it" }, isRead = true)
        add("stranger", listOf("hello", "there"), isRead = true)

        database.pruneToRetentionLimits()

        val chats = database.loadSnapshot().chats
        assertEquals(listOf("hello", "there"), chats.getValue("stranger").map { it.id })
        assertEquals((1 until 11).map { "friend-$it" }, chats.getValue("friend").map { it.id })
    }

    @Test
    fun `unread messages of a contact outlast those of strangers`() {
        trust.contacts = setOf("contact_alice")
        reopen(maxTotal = 8)
        add("mesh-alias", listOf("alice-0", "alice-1"), isRead = false)
        database.mergeAliases("contact_alice", setOf("mesh-alias"))
        repeat(10) { add("stranger-$it", listOf("spam-$it"), isRead = false) }

        database.pruneToRetentionLimits()

        assertEquals(
            listOf("alice-0", "alice-1"),
            database.loadSnapshot().chats.getValue("contact_alice").map { it.id }
        )

        // Contacts that cannot be looked up right now remain contacts.
        trust.contacts = emptySet()
        trust.isComplete = false
        repeat(10) { add("another-$it", listOf("extra-$it"), isRead = false) }
        database.pruneToRetentionLimits()
        assertEquals(2, database.loadSnapshot().chats.getValue("contact_alice").size)

        // Somebody who is no contact any more is a stranger again.
        trust.isComplete = true
        repeat(10) { add("other-$it", listOf("more-$it"), isRead = false) }
        database.pruneToRetentionLimits()
        assertFalse(database.loadSnapshot().chats.containsKey("contact_alice"))
    }

    @Test
    fun `having written to someone survives a merge, a replaced message and an undone deletion`() {
        add("mesh-alias", listOf("own-0", "hi"), isRead = true)
        assertEquals(setOf("mesh-alias"), database.writtenTo())
        // The message we wrote is long gone.
        database.deleteMessage("own-0")
        database.mergeAliases("contact_alice", setOf("mesh-alias"))
        assertEquals(setOf("contact_alice"), database.writtenTo())

        add("bob", listOf("draft"), isRead = true)
        database.replaceMessage(
            "draft", "bob", setOf("bob"), "bob", message("own-1", "me", 1L), isRead = true
        )
        assertEquals(setOf("contact_alice", "bob"), database.writtenTo())

        database.deleteConversation("bob", setOf("bob"))
        assertEquals(setOf("contact_alice"), database.writtenTo())
        database.restoreConversation(
            "bob", setOf("bob"), "bob", listOf(message("own-1", "me", 1L)), setOf("own-1"),
            writtenTo = false
        )
        assertEquals(setOf("contact_alice", "bob"), database.writtenTo())
    }

    @Test
    fun `an undone deletion spares someone we wrote to whose messages alone are left`() {
        reopen(maxTotal = 8)
        add("friend", listOf("own-0") + (0 until 4).map { "friend-$it" }, isRead = true)
        database.deleteMessage("own-0")
        val kept = database.loadSnapshot().chats.getValue("friend")
        assertTrue(database.isWrittenTo(setOf("friend")))
        database.deleteConversation("friend", setOf("friend"))
        assertFalse(database.isWrittenTo(setOf("friend")))
        repeat(8) { add("stranger-$it", listOf("spam-$it"), isRead = true) }

        database.restoreConversation(
            "friend", setOf("friend"), "friend", kept, kept.map { it.id }.toSet(),
            writtenTo = true
        )

        assertEquals(kept, database.loadSnapshot().chats["friend"])
    }

    @Test
    fun `no more is deleted than the payload limit asks for`() {
        add("friend", listOf("own-0") + (1 until 50).map { "friend-$it" }, isRead = true)
        val size = database.readableDatabase.rawQuery(
            "SELECT SUM(length(payload_ciphertext)) FROM private_messages", null
        ).use { it.moveToFirst(); it.getLong(0) }
        database.close()
        database = ConversationDatabase(
            context, databaseName, maxPayloadBytes = size - 1, storageCipher = storageCipher,
            trust = trust
        )

        database.pruneToRetentionLimits()

        assertEquals(49, database.loadSnapshot().arrivalOrder.size)
    }

    /** Messages count as ours if their ID says so. */
    private class FakeTrust : ConversationTrust {
        var contacts = emptySet<String>()
        var isComplete = true
        override fun isOwnMessage(context: Context, message: BitchatMessage) =
            message.id.startsWith("own-")
        override fun knownContacts(context: Context) = KnownContacts(contacts, isComplete)
    }

    private fun reopen(maxPerConversation: Int = 1_000, maxTotal: Int) {
        database.close()
        database = ConversationDatabase(
            context = context,
            databaseName = databaseName,
            maxMessagesPerConversation = maxPerConversation,
            maxMessagesTotal = maxTotal,
            storageCipher = storageCipher,
            trust = trust
        )
    }

    private fun add(conversationID: String, messageIDs: List<String>, isRead: Boolean) =
        messageIDs.forEach { id ->
            database.upsertMessage(
                conversationID, setOf(conversationID), conversationID,
                message(id, conversationID, 1L), isRead
            )
        }

    private fun ConversationDatabase.writtenTo(): Set<String> = readableDatabase.rawQuery(
        "SELECT conversation_id FROM conversations WHERE written_to = 1", null
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    private fun message(id: String, sender: String, timestamp: Long) = BitchatMessage(
        id = id,
        sender = sender,
        content = "hello-$id",
        timestamp = Date(timestamp),
        isPrivate = true,
        senderPeerID = "0123456789abcdef"
    )
}

/** Undoes what version 7 added. */
internal fun SQLiteDatabase.dropStrangerColumns() {
    val columns = "conversation_id, display_name, display_name_ciphertext, created_at, updated_at"
    execSQL("PRAGMA foreign_keys = OFF")
    execSQL(
        "CREATE TABLE previous (conversation_id TEXT COLLATE NOCASE PRIMARY KEY NOT NULL, " +
            "display_name TEXT, display_name_ciphertext BLOB, " +
            "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)"
    )
    execSQL("INSERT INTO previous SELECT $columns FROM conversations")
    execSQL("DROP TABLE conversations")
    execSQL("ALTER TABLE previous RENAME TO conversations")
}
