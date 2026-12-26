package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.android.board.BoardPost
import com.bitchat.android.board.BoardStore
import com.bitchat.android.board.MeshBoardTraffic
import com.bitchat.android.board.MeshNoticeBoard
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Debug-only Mesh Lab hooks for notices on the mesh board. */
internal object NoticeTestHook {
    private const val DEFAULT_TIMEOUT_MS = 60_000L
    private const val DEFAULT_LIFETIME_MS = 24 * 60 * 60 * 1000L

    suspend fun execute(context: Context, cmd: String, intent: Intent): JSONObject? = when (cmd) {
        "notice_post" -> post(context, intent)
        "notice_delete" -> delete(context, intent.required("contains"))
        "notice_list" -> list(store().posts.value)
        "notice_wait" -> wait(intent)
        else -> null
    }

    /** Posts a notice. With `age_ms` it is one we have had for that long, which only sync passes on. */
    private fun post(context: Context, intent: Intent): JSONObject {
        val mesh = MeshServiceHolder.getUnifiedOrCreate(context)
        val ageMs = intent.getIntExtra("age_ms", 0)
        val board = if (ageMs == 0) {
            MeshNoticeBoard({ mesh })
        } else {
            val postedAtMs = System.currentTimeMillis() - ageMs
            MeshNoticeBoard({ StoringMesh(mesh, postedAtMs) }, { postedAtMs })
        }
        val isPosted = board.post(
            content = intent.required("content"),
            nickname = AppStateStore.nickname.value,
            lifetimeMs = intent.getIntExtra("lifetime_ms", 0).toLong().takeIf { it > 0 } ?: DEFAULT_LIFETIME_MS,
            isUrgent = intent.getBooleanExtra("urgent", false)
        )
        return result(isPosted, "the notice was not posted")
    }

    /** Keeps a notice with the packet time it would have had, instead of sending it. */
    private class StoringMesh(mesh: MeshService, private val postedAtMs: Long) : MeshService by mesh {
        override fun sendBoardPayload(payload: ByteArray): Boolean {
            val packet = MeshBoardTraffic
                .createPacket(payload, myPeerID.hexToByteArray(), AppConstants.MESSAGE_TTL_HOPS)
                .copy(timestamp = postedAtMs.toULong())
            return MeshBoardTraffic.receive(packet, System.currentTimeMillis())
        }
    }

    private fun delete(context: Context, contains: String): JSONObject {
        val post = store().posts.value.firstOrNull { contains in it.content }
        val board = MeshNoticeBoard({ MeshServiceHolder.getUnifiedOrCreate(context) })
        return result(post != null && board.delete(post), "the notice was not deleted")
    }

    /** Waits until there is a notice with the text `contains`, or none if `gone` is set. */
    private suspend fun wait(intent: Intent): JSONObject {
        val contains = intent.required("contains")
        val isGone = intent.getBooleanExtra("gone", false)
        val posts = withTimeoutOrNull(intent.getLongExtra("timeout_ms", DEFAULT_TIMEOUT_MS)) {
            store().posts.first { posts -> posts.none { contains in it.content } == isGone }
        } ?: return result(false, "timed out")
        return list(posts.filter { contains in it.content })
    }

    private fun list(posts: List<BoardPost>): JSONObject = result(true).put(
        "notices",
        JSONArray(posts.map { post ->
            JSONObject()
                .put("id", post.postID.toHexString())
                .put("content", post.content)
                .put("nickname", post.authorNickname)
                .put("urgent", post.isUrgent)
        })
    )

    private fun store(): BoardStore = checkNotNull(MeshBoardTraffic.store) { "no notice store" }

    private fun Intent.required(name: String): String =
        requireNotNull(getStringExtra(name)) { "missing extra: $name" }

    private fun result(isOk: Boolean, error: String? = null): JSONObject =
        JSONObject().put("status", if (isOk) "ok" else "error").apply { if (!isOk) put("error", error) }
}
