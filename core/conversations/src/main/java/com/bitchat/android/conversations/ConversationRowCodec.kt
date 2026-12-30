package com.bitchat.android.conversations

import android.content.ContentValues
import android.database.Cursor
import android.util.Base64
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

/**
 * Turns messages and conversation names into rows and back.
 *
 * What a row says about people is encrypted. Column names, the fields of the encrypted payload and
 * the associated data each value is bound to are the on-disk format.
 */
internal class ConversationRowCodec(private val storageCipher: ConversationStorageCipher) {
    companion object {
        const val PARTIALLY_DELIVERED_TYPE = 6

        val MESSAGE_COLUMNS = arrayOf(
            "arrival_sequence",
            "message_id",
            "conversation_id",
            "sender",
            "content",
            "message_type",
            "sent_at",
            "received_at",
            "is_relay",
            "original_sender",
            "is_private",
            "recipient_nickname",
            "sender_peer_id",
            "mentions_json",
            "channel_name",
            "encrypted_content",
            "is_encrypted",
            "delivery_type",
            "delivery_text",
            "delivery_at",
            "delivery_reached",
            "delivery_total",
            "sender_nostr_pubkey",
            "payload_ciphertext",
            "is_read"
        )

        val LEGACY_MESSAGE_COLUMNS = MESSAGE_COLUMNS.filterNot {
            it == "payload_ciphertext" || it == "received_at"
        }.toTypedArray()
    }

    fun messageValues(
        message: BitchatMessage,
        conversationID: String,
        isRead: Boolean
    ): ContentValues = ContentValues().apply {
        put("message_id", message.id)
        put("conversation_id", conversationID)
        // Version 1 columns remain for lossless migration compatibility, but sensitive values are
        // scrubbed and only the authenticated encrypted payload is populated for new writes.
        put("sender", "")
        put("content", "")
        put("message_type", message.type.ordinal)
        put("sent_at", message.timestamp.time)
        put("received_at", System.currentTimeMillis())
        put("is_relay", message.isRelay.asInt())
        putNull("original_sender")
        put("is_private", message.isPrivate.asInt())
        putNull("recipient_nickname")
        putNull("sender_peer_id")
        putNull("mentions_json")
        putNull("channel_name")
        putNull("encrypted_content")
        put("is_encrypted", message.isEncrypted.asInt())
        putAll(deliveryValues(message.deliveryStatus, includeSensitiveText = false))
        putNull("sender_nostr_pubkey")
        put("payload_ciphertext", encryptMessagePayload(message))
        put("is_read", isRead.asInt())
    }

    fun deliveryValues(
        status: DeliveryStatus?,
        includeSensitiveText: Boolean = true
    ): ContentValues = ContentValues().apply {
        when (status) {
            null -> put("delivery_type", 0)
            DeliveryStatus.Sending -> put("delivery_type", 1)
            DeliveryStatus.Sent -> put("delivery_type", 2)
            is DeliveryStatus.Delivered -> {
                put("delivery_type", 3)
                if (includeSensitiveText) put("delivery_text", status.to) else putNull("delivery_text")
                put("delivery_at", status.at.time)
            }
            is DeliveryStatus.Read -> {
                put("delivery_type", 4)
                if (includeSensitiveText) put("delivery_text", status.by) else putNull("delivery_text")
                put("delivery_at", status.at.time)
            }
            is DeliveryStatus.Failed -> {
                put("delivery_type", 5)
                if (includeSensitiveText) put("delivery_text", status.reason) else putNull("delivery_text")
            }
            is DeliveryStatus.PartiallyDelivered -> {
                put("delivery_type", PARTIALLY_DELIVERED_TYPE)
                put("delivery_reached", status.reached)
                put("delivery_total", status.total)
            }
        }
    }

    fun readMessage(cursor: Cursor): BitchatMessage = with(cursor) {
        val messageID = string("message_id")
        val encryptedPayload = blobOrNull("payload_ciphertext")
            ?: error("Conversation message $messageID has no encrypted payload")
        val payload = decryptMessagePayload(messageID, encryptedPayload)
        BitchatMessage(
            id = messageID,
            sender = payload.sender,
            content = payload.content,
            type = BitchatMessageType.entries.getOrElse(int("message_type")) {
                BitchatMessageType.Message
            },
            timestamp = Date(long("sent_at")),
            isRelay = boolean("is_relay"),
            originalSender = payload.originalSender,
            isPrivate = boolean("is_private"),
            recipientNickname = payload.recipientNickname,
            senderPeerID = payload.senderPeerID,
            mentions = payload.mentions,
            channel = payload.channel,
            encryptedContent = payload.encryptedContent,
            isEncrypted = boolean("is_encrypted"),
            deliveryStatus = toDeliveryStatus(payload.deliveryText),
            senderNostrPubkey = payload.senderNostrPubkey,
            wireMessageID = payload.wireMessageID
        ).withStoredAuthor(payload.author)
    }

    fun readLegacyMessage(cursor: Cursor): BitchatMessage = with(cursor) {
        BitchatMessage(
            id = string("message_id"),
            sender = string("sender"),
            content = string("content"),
            type = BitchatMessageType.entries.getOrElse(int("message_type")) {
                BitchatMessageType.Message
            },
            timestamp = Date(long("sent_at")),
            isRelay = boolean("is_relay"),
            originalSender = nullableString("original_sender"),
            isPrivate = boolean("is_private"),
            recipientNickname = nullableString("recipient_nickname"),
            senderPeerID = nullableString("sender_peer_id"),
            mentions = nullableString("mentions_json")?.let(::jsonStringList),
            channel = nullableString("channel_name"),
            encryptedContent = blobOrNull("encrypted_content"),
            isEncrypted = boolean("is_encrypted"),
            deliveryStatus = toDeliveryStatus(),
            senderNostrPubkey = nullableString("sender_nostr_pubkey")
        ).withStoredAuthor(null)
    }

    fun encryptDisplayName(conversationID: String, displayName: String): ByteArray =
        storageCipher.encrypt(
            displayName.toByteArray(Charsets.UTF_8),
            conversationDisplayNameAad(conversationID)
        )

    /** Falls back to the plaintext column of rows written before names were encrypted. */
    fun readDisplayName(cursor: Cursor): String? {
        val conversationID = cursor.string("conversation_id")
        return cursor.blobOrNull("display_name_ciphertext")?.let {
            storageCipher.decrypt(it, conversationDisplayNameAad(conversationID))
                .toString(Charsets.UTF_8)
        } ?: cursor.nullableString("display_name")
    }

    fun encryptMessagePayload(message: BitchatMessage): ByteArray {
        val json = JSONObject().apply {
            put("sender", message.sender)
            put("content", message.content)
            putNullable("original_sender", message.originalSender)
            putNullable("recipient_nickname", message.recipientNickname)
            putNullable("sender_peer_id", message.senderPeerID)
            putNullable("mentions_json", message.mentions?.let(::JSONArray))
            putNullable("channel_name", message.channel)
            putNullable(
                "encrypted_content",
                message.encryptedContent?.let {
                    Base64.encodeToString(it, Base64.NO_WRAP)
                }
            )
            putNullable("delivery_text", message.deliveryStatus.sensitiveText())
            putNullable("sender_nostr_pubkey", message.senderNostrPubkey)
            putNullable("wire_message_id", message.wireMessageID)
            put("author", message.author.name)
        }
        return storageCipher.encrypt(
            json.toString().toByteArray(Charsets.UTF_8),
            messagePayloadAad(message.id)
        )
    }

    /** Empties the plaintext columns that [encryptMessagePayload] took over from version 1. */
    fun scrubLegacyPayloadColumns(values: ContentValues) {
        values.put("sender", "")
        values.put("content", "")
        values.putNull("original_sender")
        values.putNull("recipient_nickname")
        values.putNull("sender_peer_id")
        values.putNull("mentions_json")
        values.putNull("channel_name")
        values.putNull("encrypted_content")
        values.putNull("delivery_text")
        values.putNull("sender_nostr_pubkey")
    }

    /**
     * Rows of older versions have no author. Those versions named their notices "system" and left
     * out who the notice was for, while a message somebody sent always names its recipient.
     */
    private fun BitchatMessage.withStoredAuthor(stored: String?): BitchatMessage = when {
        stored != null -> copy(
            author = MessageAuthor.entries.firstOrNull { it.name == stored } ?: MessageAuthor.Other
        )
        sender == "system" && recipientNickname == null && senderNostrPubkey == null &&
            deliveryStatus == null && type == BitchatMessageType.Message ->
            copy(author = MessageAuthor.App)
        else -> this
    }

    private fun Cursor.toDeliveryStatus(deliveryText: String? = nullableString("delivery_text")):
        DeliveryStatus? = when (int("delivery_type")) {
        1 -> DeliveryStatus.Sending
        2 -> DeliveryStatus.Sent
        3 -> DeliveryStatus.Delivered(
            to = deliveryText.orEmpty(),
            at = Date(nullableLong("delivery_at") ?: 0L)
        )
        4 -> DeliveryStatus.Read(
            by = deliveryText.orEmpty(),
            at = Date(nullableLong("delivery_at") ?: 0L)
        )
        5 -> DeliveryStatus.Failed(deliveryText.orEmpty())
        PARTIALLY_DELIVERED_TYPE -> DeliveryStatus.PartiallyDelivered(
            reached = nullableInt("delivery_reached") ?: 0,
            total = nullableInt("delivery_total") ?: 0
        )
        else -> null
    }

    private fun decryptMessagePayload(
        messageID: String,
        encryptedPayload: ByteArray
    ): StoredMessagePayload {
        val json = JSONObject(
            storageCipher.decrypt(encryptedPayload, messagePayloadAad(messageID))
                .toString(Charsets.UTF_8)
        )
        return StoredMessagePayload(
            sender = json.getString("sender"),
            content = json.getString("content"),
            originalSender = json.optionalString("original_sender"),
            recipientNickname = json.optionalString("recipient_nickname"),
            senderPeerID = json.optionalString("sender_peer_id"),
            mentions = json.optionalArray("mentions_json")?.let(::jsonStringList),
            channel = json.optionalString("channel_name"),
            encryptedContent = json.optionalString("encrypted_content")?.let {
                Base64.decode(it, Base64.NO_WRAP)
            },
            deliveryText = json.optionalString("delivery_text"),
            senderNostrPubkey = json.optionalString("sender_nostr_pubkey"),
            wireMessageID = json.optionalString("wire_message_id"),
            author = json.optionalString("author")
        )
    }

    private fun messagePayloadAad(messageID: String): ByteArray =
        "message:$messageID".toByteArray(Charsets.UTF_8)

    private fun conversationDisplayNameAad(conversationID: String): ByteArray =
        "conversation:$conversationID:display-name".toByteArray(Charsets.UTF_8)

    private fun jsonStringList(json: String): List<String> {
        val array = JSONArray(json)
        return buildList(array.length()) {
            for (index in 0 until array.length()) add(array.getString(index))
        }
    }

    private fun JSONObject.putNullable(key: String, value: Any?) {
        put(key, value ?: JSONObject.NULL)
    }

    private fun JSONObject.optionalString(key: String): String? =
        if (!has(key) || isNull(key)) null else getString(key)

    private fun JSONObject.optionalArray(key: String): JSONArray? =
        if (!has(key) || isNull(key)) null else getJSONArray(key)

    private fun jsonStringList(array: JSONArray): List<String> =
        buildList(array.length()) {
            for (index in 0 until array.length()) add(array.getString(index))
        }

    private fun DeliveryStatus?.sensitiveText(): String? = when (this) {
        is DeliveryStatus.Delivered -> to
        is DeliveryStatus.Read -> by
        is DeliveryStatus.Failed -> reason
        else -> null
    }

    private data class StoredMessagePayload(
        val sender: String,
        val content: String,
        val originalSender: String?,
        val recipientNickname: String?,
        val senderPeerID: String?,
        val mentions: List<String>?,
        val channel: String?,
        val encryptedContent: ByteArray?,
        val deliveryText: String?,
        val senderNostrPubkey: String?,
        val wireMessageID: String?,
        val author: String?
    )
}
