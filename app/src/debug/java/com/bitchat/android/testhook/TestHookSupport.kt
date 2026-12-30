package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.service.MeshServiceHolder
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal const val DEFAULT_RECV_TIMEOUT_MS = 60_000L
internal const val DEFAULT_FILE_TIMEOUT_MS = 180_000L

internal fun mesh(context: Context): MeshService = MeshServiceHolder.getUnifiedOrCreate(context)

internal fun peerInfosJson(mesh: MeshService, peerIds: List<String>): JSONArray {
    val nicknames = mesh.getPeerNicknames()
    val rssi = mesh.getPeerRSSI()
    val arr = JSONArray()
    peerIds.forEach { id ->
        val info = mesh.getPeerInfo(id)
        arr.put(JSONObject()
            .put("id", id)
            .put("nickname", nicknames[id] ?: info?.nickname)
            .put("rssi", rssi[id])
            .put("direct", AppStateStore.directPeers.value.contains(id))
            .put("connected", info?.isConnected)
            .put("last_seen", info?.lastSeen)
            .put("session", mesh.getSessionState(id).toString())
            .put("fingerprint", mesh.getPeerFingerprint(id)))
    }
    return arr
}

internal fun ok(cmd: String) = JSONObject().put("status", "ok").put("cmd", cmd)

internal fun err(cmd: String, message: String) =
    JSONObject().put("status", "error").put("cmd", cmd).put("error", message)

internal fun Intent.requiredString(name: String): String =
    getStringExtra(name) ?: throw IllegalArgumentException("missing required extra: $name")

@Suppress("DEPRECATION")
internal fun Intent.longOrIntExtra(name: String, default: Long): Long {
    val raw = extras?.get(name)
    return when (raw) {
        is Number -> raw.toLong()
        is String -> raw.toLongOrNull() ?: default
        else -> default
    }
}

internal fun sha256Hex(data: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(data).toHex()

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
