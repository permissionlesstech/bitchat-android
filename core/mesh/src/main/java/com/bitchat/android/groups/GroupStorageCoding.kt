package com.bitchat.android.groups

import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Base64

fun ByteArray.toHexKey(): String = hexEncodedString()

/**
 * JSON inside the sealed files. Field names are spelled out because release builds rename
 * classes. A record that cannot be read is skipped so that it does not take the others with it.
 */
object GroupStorageCoding {
    fun encodeGroups(snapshot: GroupSnapshot): ByteArray = JsonObject().apply {
        add("groups", array(snapshot.records.values, ::encodeRecord))
        add("departed", JsonObject().apply {
            snapshot.departedEpochs.forEach { (id, epoch) -> addProperty(id, epoch) }
        })
        if (snapshot.unsolicitedDepartedEpochs.isNotEmpty()) {
            add("unsolicitedDeparted", JsonObject().apply {
                snapshot.unsolicitedDepartedEpochs.forEach { (id, epoch) -> addProperty(id, epoch) }
            })
        }
        if (snapshot.departedFounders.isNotEmpty()) {
            add("departedFounders", JsonObject().apply {
                snapshot.departedFounders.forEach { (id, digest) -> addProperty(id, digest) }
            })
        }
    }.toString().toByteArray()

    fun decodeGroups(data: ByteArray): GroupSnapshot {
        val root = parse(data)?.takeIf { it.isJsonObject }?.asJsonObject ?: return GroupSnapshot()
        val records = root.objects("groups").mapNotNull { json ->
            runCatching { decodeRecord(json) }.getOrNull()
        }
        return GroupSnapshot(
            records.associateBy { it.group.peerID },
            decodeMap(root, "departed") { it.asLong },
            decodeMap(root, "unsolicitedDeparted") { it.asLong },
            decodeMap(root, "departedFounders") { it.asString }
        )
    }

    private fun <T> decodeMap(
        root: JsonObject,
        key: String,
        decode: (JsonElement) -> T
    ): Map<String, T> =
        root[key]?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet().orEmpty().mapNotNull { entry ->
            runCatching { entry.key to decode(entry.value) }.getOrNull()
        }.toMap()

    fun encodeOutbox(messages: List<OutboxMessage>): ByteArray =
        array(messages, ::encodeMessage).toString().toByteArray()

    fun decodeOutbox(data: ByteArray): List<OutboxMessage> =
        parse(data)?.takeIf { it.isJsonArray }?.asJsonArray.orEmpty().mapNotNull { json ->
            runCatching { decodeMessage(json.asJsonObject) }.getOrNull()
        }

    private fun encodeRecord(record: GroupRecord) = JsonObject().apply {
        val group = record.group
        addProperty("id", group.groupID.hexEncodedString())
        addProperty("name", group.name)
        addProperty("epoch", group.epoch)
        addProperty("key", record.key.bytes.hexEncodedString())
        addProperty("creator", group.creatorFingerprint)
        add("admins", JsonArray().apply { group.adminFingerprints.forEach(::add) })
        addProperty("crewMode", group.crewModeEnabled)
        add("members", array(group.members) { member ->
            JsonObject().apply {
                addProperty("fingerprint", member.fingerprint)
                addProperty("signingKey", member.signingKey.hexEncodedString())
                addProperty("nickname", member.nickname)
                member.nostrPubkeyHex?.let { addProperty("nostr", it) }
                record.pending[member.fingerprint]?.let { addProperty("pending", it.name) }
                record.verifiedRoutes[member.fingerprint]?.let {
                    addProperty("verifiedNostr", it.nostrPubkeyHex)
                }
            }
        })
        addProperty("unsolicited", record.isUnsolicited)
        addProperty("unseen", record.isUnseen)
        addProperty("addedAt", record.addedAtMs)
        addProperty("findable", record.isFindable)
        add("retiredKeys", array(record.retiredKeys) { retired ->
            JsonObject().apply {
                addProperty("epoch", retired.epoch)
                addProperty("key", retired.key.bytes.hexEncodedString())
                addProperty("at", retired.retiredAtMs)
            }
        })
        addProperty("wasProtectedAtJoin", record.wasProtectedAtJoin)
    }

    private fun decodeRecord(json: JsonObject): GroupRecord? {
        val pending = mutableMapOf<String, PendingState>()
        val routes = mutableMapOf<String, VerifiedRoute>()
        val members = json.objects("members").map { item ->
            val fingerprint = item.string("fingerprint")
            val signingKey = item.string("signingKey")
            item["pending"]?.let { pending[fingerprint] = PendingState.valueOf(it.asString) }
            item["verifiedNostr"]?.let {
                routes[fingerprint] = VerifiedRoute(signingKey, it.asString)
            }
            GroupMember(
                fingerprint,
                requireNotNull(signingKey.dataFromHexString()),
                item.string("nickname"),
                item["nostr"]?.asString
            )
        }
        val group = BitchatGroup(
            requireNotNull(json.string("id").dataFromHexString()),
            json.string("name"),
            json["epoch"].asLong,
            members,
            json.string("creator"),
            json.getAsJsonArray("admins").map { it.asString },
            json["crewMode"].asBoolean
        )
        if (!group.isWellFormed) return null
        return GroupRecord(
            group,
            GroupKey(requireNotNull(json.string("key").dataFromHexString())),
            json["unsolicited"].asBoolean,
            json["unseen"].asBoolean,
            pending,
            routes,
            json["addedAt"]?.asLong ?: 0,
            json.objects("retiredKeys").map { retired ->
                RetiredGroupKey(
                    retired["epoch"].asLong,
                    GroupKey(requireNotNull(retired.string("key").dataFromHexString())),
                    retired["at"].asLong
                )
            },
            json["findable"]?.asBoolean ?: false,
            json["wasProtectedAtJoin"]?.asBoolean ?: true
        )
    }

    private fun encodeMessage(message: OutboxMessage) = JsonObject().apply {
        addProperty("group", message.conversationID)
        addProperty("id", message.messageID)
        addProperty("epoch", message.epoch)
        addProperty("payload", Base64.getEncoder().encodeToString(message.payload.bytes))
        add("waiting", JsonObject().apply {
            message.waiting.forEach { (fingerprint, attempts) -> addProperty(fingerprint, attempts) }
        })
        addProperty("mesh", message.sentOverMesh)
        addProperty("relay", message.confirmedByRelay)
        addProperty("createdAt", message.createdAtMs)
    }

    private fun decodeMessage(json: JsonObject) = OutboxMessage(
        json.string("group"),
        json.string("id"),
        json["epoch"].asLong,
        SealedPayload(Base64.getDecoder().decode(json.string("payload"))),
        json.getAsJsonObject("waiting").entrySet().associate { it.key to it.value.asInt },
        json["mesh"].asBoolean,
        json["relay"].asBoolean,
        json["createdAt"].asLong
    )

    private fun parse(data: ByteArray) =
        runCatching { JsonParser.parseString(String(data, Charsets.UTF_8)) }.getOrNull()

    private fun <T> array(items: Iterable<T>, encode: (T) -> JsonObject) =
        JsonArray().apply { items.forEach { add(encode(it)) } }

    private fun JsonArray?.orEmpty(): Iterable<JsonElement> = this ?: emptyList()
    private fun JsonObject.string(name: String): String = this[name].asString
    private fun JsonObject.objects(name: String): List<JsonObject> =
        getAsJsonArray(name)?.filter { it.isJsonObject }?.map { it.asJsonObject }.orEmpty()
}
