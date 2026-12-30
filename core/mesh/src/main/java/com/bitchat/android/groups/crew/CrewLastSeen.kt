package com.bitchat.android.groups.crew

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.abs

/**
 * What the beacons of a member told us, kept until they allow no longer: when they were last heard
 * and where that was. Unlike a live pin it may be hours old, so it always says from when it is.
 */
data class CrewLastSeen(
    val heardAtMs: Long,
    val expiresAtMs: Long,
    val batteryPercent: Int?,
    val sighting: CrewSighting?
) {
    /** A copy without what expired by [nowMs], or null once nothing is left. */
    fun pruned(nowMs: Long): CrewLastSeen? {
        if (expiresAtMs <= nowMs) return null
        return if (sighting == null || sighting.expiresAtMs > nowMs) this else copy(sighting = null)
    }

    /** With what [other] adds: the newest of either, and the better of both places. */
    internal fun merge(other: CrewLastSeen): CrewLastSeen {
        val newest = if (other.heardAtMs >= heardAtMs) other else this
        val place = when {
            sighting == null -> other.sighting
            other.sighting == null -> sighting
            else -> sighting.betterOf(other.sighting)
        }
        return newest.copy(sighting = place)
    }

    /** With the place of [pin], which was live until now, if that is the better one. */
    internal fun withLastPin(pin: CrewTimed<CrewLocationBeacon>): CrewLastSeen {
        val place = CrewSighting(pin.value, pin.sentAtMs, expiresAtMs, isOwn = true)
        return copy(sighting = sighting?.betterOf(place) ?: place)
    }

    internal val nextExpiryMs: Long get() = minOf(expiresAtMs, sighting?.expiresAtMs ?: Long.MAX_VALUE)
}

/** Where a member was at [atMs]. */
data class CrewSighting(
    val location: CrewLocationBeacon,
    val atMs: Long,
    val expiresAtMs: Long,
    /** Their own device knew and signed it. Otherwise it is where the phone was that heard them. */
    val isOwn: Boolean
) {
    /** The later one, or the more accurate of two from about the same time. */
    internal fun betterOf(other: CrewSighting): CrewSighting = when {
        abs(other.atMs - atMs) > SAME_TIME_MS -> if (other.atMs > atMs) other else this
        other.location.accuracyMeters == location.accuracyMeters -> if (other.atMs > atMs) other else this
        else -> if (other.location.accuracyMeters < location.accuracyMeters) other else this
    }

    private companion object {
        const val SAME_TIME_MS = 90_000L
    }
}

/** Everything about members last seen that outlives the app, by conversation ID and fingerprint. */
data class CrewLastSeenSnapshot(
    val seen: Map<String, Map<String, CrewLastSeen>> = emptyMap(),
    /** When members asked to forget where they had been, so that no late report brings it back. */
    val forgotten: Map<String, Map<String, Long>> = emptyMap()
) {
    val isEmpty: Boolean get() = seen.isEmpty() && forgotten.isEmpty()

    /** JSON for a sealed file. Field names are spelled out because release builds rename classes. */
    fun encode(): ByteArray = JsonObject().apply {
        add("seen", JsonArray().also { array ->
            seen.forEachMember { conversationID, fingerprint, last ->
                array.add(entry(conversationID, fingerprint).apply {
                    addProperty("heardAt", last.heardAtMs)
                    addProperty("expiresAt", last.expiresAtMs)
                    last.batteryPercent?.let { addProperty("battery", it) }
                    last.sighting?.let {
                        addProperty("lat", it.location.latitudeMicrodegrees)
                        addProperty("lon", it.location.longitudeMicrodegrees)
                        addProperty("accuracy", it.location.accuracyMeters)
                        addProperty("placeAt", it.atMs)
                        addProperty("placeExpiresAt", it.expiresAtMs)
                        addProperty("own", it.isOwn)
                    }
                })
            }
        })
        add("forgotten", JsonArray().also { array ->
            forgotten.forEachMember { conversationID, fingerprint, atMs ->
                array.add(entry(conversationID, fingerprint).apply { addProperty("at", atMs) })
            }
        })
    }.toString().toByteArray()

    companion object {
        fun decode(data: ByteArray): CrewLastSeenSnapshot = runCatching {
            val root = JsonParser.parseString(String(data, Charsets.UTF_8)).asJsonObject
            CrewLastSeenSnapshot(
                members(root, "seen") { json ->
                    CrewLastSeen(
                        json["heardAt"].asLong,
                        json["expiresAt"].asLong,
                        json["battery"]?.asInt,
                        json["lat"]?.let { latitude ->
                            CrewSighting(
                                CrewFindPosition(latitude.asInt, json["lon"].asInt, json["accuracy"].asInt)
                                    .toLocation(),
                                json["placeAt"].asLong,
                                json["placeExpiresAt"].asLong,
                                json["own"].asBoolean
                            )
                        }
                    )
                },
                members(root, "forgotten") { it["at"].asLong }
            )
        }.getOrDefault(CrewLastSeenSnapshot())

        private fun entry(conversationID: String, fingerprint: String) = JsonObject().apply {
            addProperty("group", conversationID)
            addProperty("member", fingerprint)
        }

        private fun <T> Map<String, Map<String, T>>.forEachMember(action: (String, String, T) -> Unit) =
            forEach { (conversationID, members) ->
                members.forEach { (fingerprint, value) -> action(conversationID, fingerprint, value) }
            }

        /** An entry that cannot be read is skipped, so that it does not take the others with it. */
        private fun <T : Any> members(
            root: JsonObject,
            name: String,
            decode: (JsonObject) -> T
        ): Map<String, Map<String, T>> = root.getAsJsonArray(name).orEmpty().mapNotNull { element ->
            runCatching {
                val json = element.asJsonObject
                Triple(json["group"].asString, json["member"].asString, decode(json))
            }.getOrNull()
        }.groupBy({ it.first }, { it.second to it.third }).mapValues { it.value.toMap() }

        private fun JsonArray?.orEmpty() = this?.toList().orEmpty()
    }
}
