package com.bitchat.watch.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.watch.groups.WearGroupRuntime
import org.json.JSONArray
import org.json.JSONObject

/** Crew commands for Mesh Lab (debug builds only), named as in the phone's `GroupTestHook`. */
internal object CrewTestHook {
    fun execute(context: Context, cmd: String, intent: Intent): JSONObject? {
        val groups = WearGroupRuntime.getInstance(context)
        when (cmd) {
            "crew_find_set" -> groups.setCrewFindable(
                requireNotNull(intent.getStringExtra("group")) { "missing extra: group" },
                intent.getBooleanExtra("enabled", true)
            )
            "crew_state" -> Unit
            else -> return null
        }
        return state(groups)
    }

    private fun state(groups: WearGroupRuntime): JSONObject {
        val nowMs = System.currentTimeMillis()
        val members = JSONArray()
        groups.crewPins.value.forEach { (group, pins) ->
            pins.values.mapNotNull { it.pruned(nowMs) }.forEach { pin ->
                val seen = pin.lastSeen
                members.put(
                    JSONObject()
                        .put("group", group)
                        .put("fingerprint", pin.fingerprint)
                        .put("is_live", pin.location != null)
                        .put("heard_at_ms", seen?.heardAtMs)
                        .put("seen_until_ms", seen?.expiresAtMs)
                        .put("seen_lat_micro", seen?.sighting?.location?.latitudeMicrodegrees)
                        .put("seen_lon_micro", seen?.sighting?.location?.longitudeMicrodegrees)
                        .put("seen_accuracy", seen?.sighting?.location?.accuracyMeters)
                        .put("seen_is_own", seen?.sighting?.isOwn)
                )
            }
        }
        return JSONObject()
            .put("status", "ok")
            .put("groups", JSONArray(groups.groups.value.map { it.peerID }))
            .put("findable_groups", JSONArray(groups.crewFindable.value.toList()))
            .put("members", members)
    }
}
