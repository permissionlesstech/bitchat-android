package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewLocationBeacon
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Private-group commands for Mesh Lab (debug builds only). Groups are named by their
 * conversation ID, `group_<32 hex>`. People are named by their fingerprint.
 */
internal object GroupTestHook {
    private const val DEFAULT_TIMEOUT_MS = 60_000L

    suspend fun execute(context: Context, cmd: String, intent: Intent): JSONObject? {
        val groups = GroupRuntime.getInstance(context)
        return when (cmd) {
            "group_create" -> result(
                groups.create(intent.required("name"), intent.list("invitees"))
            )
            "group_invite" -> result(
                groups.invite(intent.required("group"), intent.list("fingerprints"))
            )
            "group_remove" -> result(
                groups.remove(intent.required("group"), intent.required("fingerprint"))
            )
            "group_admin" -> result(
                groups.setAdmin(
                    intent.required("group"),
                    intent.required("fingerprint"),
                    intent.getBooleanExtra("enabled", true)
                )
            )
            "group_leave" -> result(groups.leave(intent.required("group")))
            "group_send" -> JSONObject().put(
                "status",
                if (groups.send(intent.required("content"), intent.required("group"))) "ok"
                else "error"
            )
            "group_state" -> state(groups)
            "group_routes" -> routes(groups, intent)
            "group_wait" -> waitFor(groups, intent)
            "group_candidates" -> JSONObject().put("status", "ok").put(
                "candidates",
                JSONArray(groups.inviteCandidates().map { it.fingerprint })
            )
            "crew_send_pin" -> crewSendPin(groups, intent)
            "crew_send_checkin" -> crewSendCheckIn(groups, intent)
            "crew_state" -> crewState(groups)
            "crew_wait" -> crewWait(groups, intent)
            "crew_find_set" -> {
                groups.setCrewFindable(intent.required("group"), intent.getBooleanExtra("enabled", true))
                crewState(groups)
            }
            "crew_help_set" -> {
                groups.setHelpsFindCrews(intent.getBooleanExtra("enabled", true))
                crewState(groups)
            }
            "crew_look_up" -> crewLookUp(groups, intent)
            else -> null
        }
    }

    /** Sends a strictly synthetic pin near 0°/0° without ever touching device location. */
    private suspend fun crewSendPin(groups: GroupRuntime, intent: Intent): JSONObject {
        val group = intent.required("group")
        val pin = requireNotNull(intent.syntheticBeacon()) { "missing or non-synthetic pin coordinates" }
        val viaRelays = intent.getBooleanExtra("via_relays", false)
        val ok = groups.withCoordinator { sendCrewLocation(group, pin, viaRelays) }
        return JSONObject()
            .put("status", if (ok) "ok" else "error")
            .put("lat_micro", pin.latitudeMicrodegrees)
            .put("lon_micro", pin.longitudeMicrodegrees)
    }

    /** Sends a Crew check-in with optional strictly synthetic coordinates near 0°/0°. */
    private suspend fun crewSendCheckIn(groups: GroupRuntime, intent: Intent): JSONObject {
        val group = intent.required("group")
        val status = CrewCheckInStatus.valueOf(intent.required("status_name").uppercase())
        val pin = intent.syntheticBeacon()
        val viaRelays = intent.getBooleanExtra("via_relays", true)
        val ok = groups.withCoordinator { sendCrewCheckIn(group, status, pin, viaRelays) }
        return JSONObject()
            .put("status", if (ok) "ok" else "error")
            .put("sent", ok)
            .put("checkin_status", status.name)
            .put("has_pin", pin != null)
    }

    private fun crewState(groups: GroupRuntime): JSONObject {
        val nowMs = System.currentTimeMillis()
        val byGroup = JSONObject()
        groups.crewPins.value.forEach { (groupID, pins) ->
            val members = JSONArray()
            pins.values.mapNotNull { it.pruned(nowMs) }.forEach { pin ->
                val obj = JSONObject()
                    .put("fingerprint", pin.fingerprint)
                    .put("nickname", pin.nickname)
                    .put("updated_at_ms", pin.updatedAtMs)
                pin.location?.value?.let { loc ->
                    obj.put("lat_micro", loc.latitudeMicrodegrees)
                        .put("lon_micro", loc.longitudeMicrodegrees)
                        .put("accuracy", loc.accuracyMeters)
                        .put("ttl", loc.ttlSeconds)
                }
                pin.checkIn?.value?.let { checkIn ->
                    obj.put("checkin_status", checkIn.status.name)
                }
                pin.lastSeen?.let { seen ->
                    obj.put("heard_at_ms", seen.heardAtMs).put("seen_until_ms", seen.expiresAtMs)
                    seen.sighting?.let {
                        obj.put("seen_lat_micro", it.location.latitudeMicrodegrees)
                            .put("seen_lon_micro", it.location.longitudeMicrodegrees)
                            .put("seen_accuracy", it.location.accuracyMeters)
                            .put("seen_at_ms", it.atMs)
                            .put("seen_is_own", it.isOwn)
                    }
                }
                pin.batteryPercent?.let { obj.put("battery", it) }
                members.put(obj)
            }
            byGroup.put(groupID, members)
        }
        return JSONObject()
            .put("status", "ok")
            .put("pins", byGroup)
            .put("sharing_groups", JSONArray(groups.crewSharing.value.keys.toList()))
            .put("findable_groups", JSONArray(groups.crewFindable.value.toList()))
            .put("helps_find", groups.helpsFindCrews.value)
            .put("locator_initialized", groups.isCrewLocatorInitialized)
            .put("app_location_enabled", LiveLocationPrivacyGate.isEnabled)
    }

    /** Asks the relays about a crew, as its open radar does, until [intent]'s member was seen. */
    private suspend fun crewLookUp(groups: GroupRuntime, intent: Intent): JSONObject = coroutineScope {
        val group = intent.required("group")
        val fingerprint = intent.required("fingerprint").lowercase()
        val sinceMs = intent.getLongExtra("since_ms", 0)
        require(GroupIds.isGroup(group))
        val lookUp = launch { groups.lookUpCrew(group) }
        val seen = withTimeoutOrNull(intent.getLongExtra("timeout_ms", DEFAULT_TIMEOUT_MS)) {
            groups.crewPins.first { pins ->
                (pins[group]?.get(fingerprint)?.lastSeen?.heardAtMs ?: -1) >= sinceMs
            }
        } != null
        lookUp.cancel()
        crewState(groups).put("status", if (seen) "ok" else "error").put("reached", seen)
    }

    private suspend fun crewWait(groups: GroupRuntime, intent: Intent): JSONObject {
        val group = intent.required("group")
        val fingerprint = intent.getStringExtra("fingerprint")?.lowercase()
        val latMicro = intent.getStringExtra("lat_micro")?.toIntOrNull()
        val lonMicro = intent.getStringExtra("lon_micro")?.toIntOrNull()
        val checkInStatus = intent.getStringExtra("checkin_status")?.uppercase()
        val absent = intent.getBooleanExtra("absent", false)
        require(GroupIds.isGroup(group))
        fun reached(): Boolean {
            val nowMs = System.currentTimeMillis()
            val groupPins = groups.crewPins.value[group].orEmpty().values.mapNotNull { it.pruned(nowMs) }
            if (absent) {
                return if (fingerprint != null) groupPins.none { it.fingerprint == fingerprint }
                else groupPins.isEmpty()
            }
            return groupPins.any { pin ->
                (fingerprint == null || pin.fingerprint == fingerprint) &&
                    (latMicro == null || pin.location?.value?.latitudeMicrodegrees == latMicro) &&
                    (lonMicro == null || pin.location?.value?.longitudeMicrodegrees == lonMicro) &&
                    (checkInStatus == null || pin.checkIn?.value?.status?.name == checkInStatus)
            }
        }
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_TIMEOUT_MS)
        val done = withTimeoutOrNull(timeoutMs) {
            groups.crewPins.first { reached() }
        } != null
        return crewState(groups)
            .put("status", if (done) "ok" else "error")
            .put("reached", done)
    }

    private fun Intent.syntheticBeacon(): CrewLocationBeacon? {
        val lat = getStringExtra("lat")?.toDoubleOrNull() ?: return null
        val lon = getStringExtra("lon")?.toDoubleOrNull() ?: return null
        require(abs(lat) <= 1.0 && abs(lon) <= 1.0) {
            "Mesh Lab crew hooks only accept synthetic coordinates within +/-1 degree of 0/0"
        }
        val accuracy = getIntExtra("accuracy", 12)
        val battery = getIntExtra("battery", -1).takeIf { it in 0..100 }
        val ttl = getIntExtra("ttl", 120)
        return CrewLocationBeacon.of(
            latitude = lat,
            longitude = lon,
            accuracyMeters = accuracy,
            headingDegrees = null,
            batteryPercent = battery,
            ttlSeconds = ttl
        )
    }

    private fun result(result: GroupCommandResult) = JSONObject()
        .put("status", if (result.success) "ok" else "error")
        .put("message", result.message)
        .put("group", result.conversationID)

    private fun state(groups: GroupRuntime) = JSONObject().put("status", "ok").put(
        "groups",
        JSONArray(
            groups.groups.value.map { group ->
                val messages = AppStateStore.privateMessages.value[group.peerID].orEmpty()
                JSONObject()
                    .put("group", group.peerID)
                    .put("name", group.name)
                    .put("epoch", group.epoch)
                    .put("creator", group.creatorFingerprint)
                    .put("admins", JSONArray(group.adminFingerprints))
                    .put("crew_mode", group.crewModeEnabled)
                    .put("live_listeners", groups.liveListenerCount(group.peerID))
                    .put("internet_listeners", groups.internetListenerCount(group.peerID))
                    .put(
                        "members",
                        JSONArray(
                            group.members.map {
                                JSONObject()
                                    .put("fingerprint", it.fingerprint)
                                    .put("has_nostr_route", it.nostrPubkeyHex != null)
                            }
                        )
                    )
                    .put(
                        "messages",
                        JSONArray(
                            messages.map {
                                JSONObject()
                                    .put("sender", it.sender)
                                    .put("content", it.content)
                                    .put("status", it.deliveryStatus?.javaClass?.simpleName)
                            }
                        )
                    )
            }
        )
    )

    /** Route reachability and aggregate non-system message count for a group (no private text). */
    private fun routes(groups: GroupRuntime, intent: Intent): JSONObject {
        val group = intent.required("group")
        require(GroupIds.isGroup(group))
        val messageCount = AppStateStore.privateMessages.value[group].orEmpty()
            .count { !it.isAppNotice }
        return JSONObject()
            .put("status", "ok")
            .put("group", group)
            .put("is_member", groups.isMember(group))
            .put("live_listeners", groups.liveListenerCount(group))
            .put("internet_listeners", groups.internetListenerCount(group))
            .put("internet_only_listeners", groups.internetOnlyListenerCount(group))
            .put("can_reach_internet", groups.canReachWalkieOverInternet(group))
            .put("nostr_connected", groups.isNostrConnected())
            .put("message_count", messageCount)
    }

    /** Waits until a group reaches an epoch, contains a message, or is gone. */
    private suspend fun waitFor(groups: GroupRuntime, intent: Intent): JSONObject {
        val group = intent.required("group")
        val epoch = intent.getIntExtra("epoch", -1).toLong()
        val contains = intent.getStringExtra("contains")
        val absent = intent.getBooleanExtra("absent", false)
        require(GroupIds.isGroup(group))
        fun reached(): Boolean {
            val current = groups.groups.value.firstOrNull { it.peerID == group }
            if (absent) return current == null
            if (current == null || current.epoch < epoch) return false
            return contains == null || AppStateStore.privateMessages.value[group].orEmpty()
                .any { !it.isAppNotice && it.content.contains(contains) }
        }
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_TIMEOUT_MS)
        val done = withTimeoutOrNull(timeoutMs) {
            combine(groups.groups, AppStateStore.privateMessages) { _, _ -> reached() }
                .first { it }
        } != null
        return state(groups).put("status", if (done) "ok" else "error")
            .put("reached", done)
    }

    private fun Intent.required(name: String): String =
        requireNotNull(getStringExtra(name)) { "missing extra: $name" }

    private fun Intent.list(name: String): List<String> =
        getStringExtra(name).orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
}
