package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Date

/** Puts made-up peers and their messages on the screen, for work on one device. */
internal object SyntheticPeerHook {
    fun execute(context: Context, cmd: String, intent: Intent): JSONObject? = when (cmd) {
        "inject_peers" -> injectPeers(intent.getStringExtra("peers"))
        "inject_synthetic_peer" -> injectSyntheticPeer(context, intent)
        else -> null
    }

    /**
     * Debug-only state injection for testing peer-list consumers such as notifications.
     * A blank or missing comma-separated value restores the empty state.
     */
    private fun injectPeers(commaSeparatedPeers: String?): JSONObject {
        val peers = commaSeparatedPeers
            .orEmpty()
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
        AppStateStore.setPeers(peers)
        return ok("inject_peers").put("peers", JSONArray(peers))
    }

    /**
     * Debug-only synthetic peer for single-device UI testing: nickname, optional mesh timeline
     * message, and optional private conversation thread (see issue #856).
     *
     * Extras: [name] (required unless clearing), [peer] (optional id), [mesh_message],
     * [private_message]. Pass an empty [name] or set extra [clear]=true to remove the synthetic
     * peer from mesh state and [AppStateStore], along with its injected messages.
     */
    private fun injectSyntheticPeer(context: Context, intent: Intent): JSONObject =
        executeInjectSyntheticPeer(mesh(context), intent)

    internal fun executeInjectSyntheticPeer(mesh: MeshService, intent: Intent): JSONObject {
        val defaultPeerId = "debug-synthetic-peer"
        val peerID = intent.getStringExtra("peer")?.trim().orEmpty().ifBlank { defaultPeerId }
        val clearing = intent.getBooleanExtra("clear", false) ||
            intent.getStringExtra("name")?.trim()?.isEmpty() == true

        if (clearing) {
            return clearSyntheticPeer(mesh, peerID)
        }

        val name = intent.getStringExtra("name")?.trim().orEmpty()
        if (name.isEmpty()) {
            return err("inject_synthetic_peer", "missing required extra: name")
        }

        val (noiseKey, signingKey) = syntheticPeerKeys(peerID)
        mesh.updatePeerInfo(
            peerID = peerID,
            nickname = name,
            noisePublicKey = noiseKey,
            signingPublicKey = signingKey,
            isVerified = true
        )

        val peers = (AppStateStore.peers.value + peerID).distinct()
        AppStateStore.setPeers(peers)

        val meshMessage = intent.getStringExtra("mesh_message")?.trim().orEmpty()
        if (meshMessage.isNotEmpty()) {
            val msgId = syntheticMeshMessageId(peerID)
            AppStateStore.removePublicMessage(msgId)
            AppStateStore.addPublicMessage(
                BitchatMessage(
                    id = msgId,
                    sender = name,
                    content = meshMessage,
                    timestamp = Date(),
                    senderPeerID = peerID,
                )
            )
        }

        val privateMessage = intent.getStringExtra("private_message")?.trim().orEmpty()
        if (privateMessage.isNotEmpty()) {
            val msgId = syntheticPrivateMessageId(peerID)
            AppStateStore.removePrivateMessage(msgId)
            AppStateStore.addPrivateMessage(
                peerID,
                BitchatMessage(
                    id = msgId,
                    sender = name,
                    content = privateMessage,
                    timestamp = Date(),
                    senderPeerID = peerID,
                    isPrivate = true,
                ),
                forceRead = false
            )
        }

        return ok("inject_synthetic_peer")
            .put("peer", peerID)
            .put("name", name)
            .put("peers", JSONArray(peers))
            .put("mesh_message", meshMessage.ifEmpty { JSONObject.NULL })
            .put("private_message", privateMessage.ifEmpty { JSONObject.NULL })
    }

    private fun clearSyntheticPeer(mesh: MeshService, peerID: String): JSONObject {
        val meshMsgId = syntheticMeshMessageId(peerID)
        val dmMsgId = syntheticPrivateMessageId(peerID)

        val hadPublicMessage = AppStateStore.hasPublicMessageById(meshMsgId)
        AppStateStore.removePublicMessage(meshMsgId)

        // Delete the private thread while mesh still resolves peerID -> fingerprint so canonical
        // contact_<fingerprint> conversations, display names, and unread counts are all cleaned up.
        val deletedPrivateMessageIds = AppStateStore.deletePrivateConversation(peerID)
        val hadPrivateMessage = dmMsgId in deletedPrivateMessageIds ||
            AppStateStore.privateMessages.value.values.any { list -> list.any { it.id == dmMsgId } }
        AppStateStore.removePrivateMessage(dmMsgId)

        val remaining = AppStateStore.peers.value.filter { it != peerID }
        val removedFromMesh = removePeerFromMesh(mesh, peerID)
        AppStateStore.setPeers(remaining)

        return ok("inject_synthetic_peer")
            .put("cleared", true)
            .put("peer", peerID)
            .put("peers", JSONArray(remaining))
            .put("mesh_peer_removed", removedFromMesh)
            .put("public_message_removed", hadPublicMessage)
            .put("private_message_removed", hadPrivateMessage)
            .put("nickname", mesh.getPeerNicknames()[peerID] ?: JSONObject.NULL)
    }

    private fun syntheticMeshMessageId(peerID: String): String = "testhook-synthetic-mesh-$peerID"

    private fun syntheticPrivateMessageId(peerID: String): String = "testhook-synthetic-dm-$peerID"

    private fun syntheticPeerKeys(peerID: String): Pair<ByteArray, ByteArray> {
        val seed = MessageDigest.getInstance("SHA-256").digest("testhook-synthetic:$peerID".toByteArray())
        val noiseKey = seed.copyOfRange(0, 32)
        val signingKey = MessageDigest.getInstance("SHA-256").digest(noiseKey)
        return noiseKey to signingKey
    }
}
