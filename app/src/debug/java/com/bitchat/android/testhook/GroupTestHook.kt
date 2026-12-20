package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.android.groups.GroupCommandResult
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.services.AppStateStore
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
        // Looked up by each command from the application, so the objects are the graph's.
        val graph = EntryPointAccessors.fromApplication(
            context.applicationContext,
            TestHookDependencies::class.java
        )
        val groups = graph.groupRuntime()
        val store = graph.appStateStore()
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
            "group_state" -> state(groups, store)
            "group_wait" -> waitFor(groups, store, intent)
            "group_candidates" -> JSONObject().put("status", "ok").put(
                "candidates",
                JSONArray(groups.inviteCandidates().map { it.fingerprint })
            )
            else -> null
        }
    }

    private fun result(result: GroupCommandResult) = JSONObject()
        .put("status", if (result.success) "ok" else "error")
        .put("message", result.message)
        .put("group", result.conversationID)

    private fun state(groups: GroupRuntime, store: AppStateStore) = JSONObject().put("status", "ok").put(
        "groups",
        JSONArray(
            groups.groups.value.map { group ->
                val messages = store.privateMessages.value[group.peerID].orEmpty()
                JSONObject()
                    .put("group", group.peerID)
                    .put("name", group.name)
                    .put("epoch", group.epoch)
                    .put("creator", group.creatorFingerprint)
                    .put("admins", JSONArray(group.adminFingerprints))
                    .put("crew_mode", group.crewModeEnabled)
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

    /** Waits until a group reaches an epoch, contains a message, or is gone. */
    private suspend fun waitFor(groups: GroupRuntime, store: AppStateStore, intent: Intent): JSONObject {
        val group = intent.required("group")
        val epoch = intent.getIntExtra("epoch", -1).toLong()
        val contains = intent.getStringExtra("contains")
        val absent = intent.getBooleanExtra("absent", false)
        require(GroupIds.isGroup(group))
        fun reached(): Boolean {
            val current = groups.groups.value.firstOrNull { it.peerID == group }
            if (absent) return current == null
            if (current == null || current.epoch < epoch) return false
            return contains == null || store.privateMessages.value[group].orEmpty()
                .any { it.sender != "system" && it.content.contains(contains) }
        }
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_TIMEOUT_MS)
        val done = withTimeoutOrNull(timeoutMs) {
            combine(groups.groups, store.privateMessages) { _, _ -> reached() }
                .first { it }
        } != null
        return state(groups, store).put("status", if (done) "ok" else "error")
            .put("reached", done)
    }

    private fun Intent.required(name: String): String =
        requireNotNull(getStringExtra(name)) { "missing extra: $name" }

    private fun Intent.list(name: String): List<String> =
        getStringExtra(name).orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
}
