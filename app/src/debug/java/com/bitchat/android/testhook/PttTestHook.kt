package com.bitchat.android.testhook

import android.content.Context
import android.content.Intent
import com.bitchat.android.chat.media.PrivateMediaRecipientResolver
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.features.voice.LiveVoiceCapture
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.MemberRoute
import com.bitchat.android.groups.WalkiePttPayload
import com.bitchat.android.mesh.TransferProgressManager
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.util.Date
import java.util.UUID

/** Speaks a synthetic burst live to a peer, the mesh or a group, and tunes the walkie-talkie. */
internal object PttTestHook {
    suspend fun execute(context: Context, cmd: String, intent: Intent): JSONObject? = when (cmd) {
        "ptt_send" -> pttSend(context, intent)
        "walkie_tune" -> walkieTune(context, intent)
        else -> null
    }

    private suspend fun pttSend(context: Context, intent: Intent): JSONObject {
        val requestedPeer = intent.getStringExtra("peer")
        val durationMs = intent.longOrIntExtra("duration_ms", 1_500L).coerceIn(700L, 10_000L)
        val timeoutMs = intent.getLongExtra("timeout_ms", DEFAULT_FILE_TIMEOUT_MS)
        val allowInternetFallback = intent.getBooleanExtra("allow_internet_fallback", false)
        val mesh = mesh(context)
        LiveVoicePreferences.setEnabled(context, true)
        intent.getStringExtra("group")?.let { group ->
            return pttSendToGroup(context, group, durationMs, timeoutMs, allowInternetFallback)
        }
        val recipient = requestedPeer?.let {
            PrivateMediaRecipientResolver.resolve(it, mesh)
                ?: return err("ptt_send", "no active mesh route for private conversation")
        }
        if (recipient != null && !mesh.hasEstablishedSession(recipient.meshPeerID)) {
            val handshake = NoiseTestHook.handshake(context, recipient.meshPeerID, intent)
            if (handshake.optString("status") != "ok") return handshake.put("cmd", "ptt_send")
        }
        val target = LiveVoiceTarget { payload -> mesh.sendVoiceFrame(recipient?.meshPeerID, payload) }
        val burst = captureTone(context, target, durationMs)
            ?: return err("ptt_send", "live codec did not produce a finalized note")
        val packet = burst.note
        val encoded = packet.encode() ?: return err("ptt_send", "failed to encode finalized note")
        val transferId = sha256Hex(encoded)
        return coroutineScope {
            val completion = async(Dispatchers.Default) {
                TransferProgressManager.events.first { it.transferId == transferId && it.completed }
            }
            delay(50)
            val sendError = FileTestHook.dispatchFileSend(
                context,
                intent,
                mesh,
                recipient?.meshPeerID,
                packet,
                transferId
            )
            if (sendError != null) {
                completion.cancel()
                return@coroutineScope sendError.put("cmd", "ptt_send")
            }
            val event = withTimeoutOrNull(timeoutMs) { completion.await() }
                ?: return@coroutineScope err("ptt_send", "timeout waiting for finalized note transfer")
            if (event.failed) return@coroutineScope err("ptt_send", "finalized note transfer failed")
            burst.result(if (recipient == null) "public" else "dm", durationMs)
        }
    }

    /** A finished synthetic hold: what was streamed live, and the note that follows it. */
    private class ToneBurst(
        val file: File,
        val note: BitchatFilePacket,
        private val capture: LiveVoiceCapture
    ) {
        val encodedDurationMs: Long get() = capture.lastDurationMs

        fun result(scope: String, durationMs: Long): JSONObject {
            val stats = capture.stats()
            return ok("ptt_send")
                .put("live", true)
                .put("scope", scope)
                .put("duration_ms", durationMs)
                .put("burst_id", LiveVoiceManager.burstIDFromVoiceFileName(file.name))
                .put("bytes", note.content.size)
                .put("queued_pcm_frames", stats.queuedPcmFrames)
                .put("encoded_frames", stats.encodedFrames)
                .put("data_packets", stats.dataPackets)
                .put("dropped_oversize_frames", stats.droppedOversizeFrames)
                .put("outbound_packets", stats.outboundPackets)
                .put("delivered_packets", stats.deliveredPackets)
        }
    }

    /** Streams a synthetic tone, never the microphone, to [target]. */
    private suspend fun captureTone(
        context: Context,
        target: LiveVoiceTarget,
        durationMs: Long
    ): ToneBurst? {
        val capture = LiveVoiceCapture(
            File(context.filesDir, "voicenotes/outgoing"),
            target,
            syntheticPcm = true
        )
        val pendingFile = capture.start() ?: return null
        delay(durationMs)
        val file = capture.stop(canceled = false)
        if (file != pendingFile || !file.isFile) return null
        val content = withContext(Dispatchers.IO) { file.readBytes() }
        val note = BitchatFilePacket(
            fileName = file.name,
            fileSize = content.size.toLong(),
            mimeType = "audio/mp4",
            content = content
        )
        return ToneBurst(file, note, capture)
    }

    /**
     * Speaks live to the group members in range (or falls back to internet-only encoding when
     * [allowInternetFallback] is set and Nostr group routes are available), then uploads the note
     * over Blossom. `note_status` is how that went; the live part does not depend on it.
     */
    private suspend fun pttSendToGroup(
        context: Context,
        group: String,
        durationMs: Long,
        timeoutMs: Long,
        allowInternetFallback: Boolean = false
    ): JSONObject {
        val groups = GroupRuntime.getInstance(context)
        val listeners = groups.liveListenerCount(group)
        val internetListeners = groups.internetListenerCount(group)
        val meshTarget = groups.liveVoiceTarget(group)
        val target = meshTarget ?: run {
            val hasKnownInternetRoute = allowInternetFallback && groups.isMember(group) &&
                groups.memberRoutes(group).values.any { it == MemberRoute.NOSTR }
            if (!hasKnownInternetRoute) {
                return err("ptt_send", "no group member in range")
            }
            val rawGroupID = GroupIds.groupID(group)
                ?: return err("ptt_send", "invalid group id")
            object : LiveVoiceTarget {
                override val groupID: ByteArray = rawGroupID
                override fun send(packet: ByteArray) = Unit
            }
        }
        val usedMesh = meshTarget != null
        val burst = captureTone(context, target, durationMs)
            ?: return err("ptt_send", "live codec did not produce a finalized note")
        val messageID = UUID.randomUUID().toString().uppercase()
        val shown = AppStateStore.addPrivateMessageDurably(
            group,
            BitchatMessage(
                id = messageID,
                sender = AppStateStore.nickname.value.orEmpty(),
                content = burst.file.absolutePath,
                type = BitchatMessageType.Audio,
                timestamp = Date(),
                isPrivate = true,
                senderPeerID = mesh(context).myPeerID,
                deliveryStatus = DeliveryStatus.PartiallyDelivered(0, 100),
                wireMessageID = messageID,
                author = MessageAuthor.Me
            ),
            forceRead = true
        )
        if (!shown) return err("ptt_send", "the note could not be saved to the group")
        val burstIdHex = LiveVoiceManager.burstIDFromVoiceFileName(burst.file.name)
        val encodedDurationMs = burst.encodedDurationMs.takeIf { it > 0L } ?: durationMs
        val walkiePtt = burstIdHex?.let { WalkiePttPayload.fromBurstIdHex(it, encodedDurationMs) }
        RemoteMediaService.getInstance(context).send(
            group,
            "",
            messageID,
            burst.note,
            WalkieMediaSendOptions(walkiePtt = walkiePtt, streamedLiveOverMesh = usedMesh)
        )
        val status = withTimeoutOrNull(timeoutMs) {
            AppStateStore.privateMessages
                .mapNotNull { chats ->
                    chats[group].orEmpty().firstOrNull { it.id == messageID }?.deliveryStatus
                }
                .first {
                    it !is DeliveryStatus.PartiallyDelivered &&
                        (usedMesh || it !is DeliveryStatus.Sending)
                }
        }
        return burst.result("group", durationMs)
            .put("live", usedMesh)
            .put("transport", if (usedMesh) "mesh+internet" else "internet")
            .put("listeners", listeners)
            .put("internet_listeners", groups.internetListenerCount(group).coerceAtLeast(internetListeners))
            .put("note_status", status?.javaClass?.simpleName)
    }

    private fun walkieTune(context: Context, intent: Intent): JSONObject {
        val scopeName = (intent.getStringExtra("scope") ?: "group").lowercase()
        val peer = intent.getStringExtra("peer")
        val clear = intent.getBooleanExtra("clear", false)
        val foreground = intent.getBooleanExtra("foreground", true)
        val liveVoice = LiveVoiceManager.getInstance(context)
        liveVoice.setAppForeground(foreground)
        LiveVoicePreferences.setEnabled(context, true)
        if (clear) {
            liveVoice.clearWalkieTuning()
            return ok("walkie_tune")
                .put("tuned_scope", JSONObject.NULL)
                .put("tuned_peer", JSONObject.NULL)
                .put("cleared", true)
                .put("foreground", foreground)
        }
        val liveScope = when (scopeName) {
            "public" -> LiveVoiceScope.PUBLIC_MESH
            "dm" -> LiveVoiceScope.DIRECT_MESSAGE
            "group" -> LiveVoiceScope.GROUP
            else -> return err("walkie_tune", "invalid scope: $scopeName")
        }
        if (liveScope != LiveVoiceScope.PUBLIC_MESH && peer.isNullOrBlank()) {
            return err("walkie_tune", "missing required extra: peer")
        }
        val targetPeer = if (liveScope == LiveVoiceScope.PUBLIC_MESH) null else peer
        liveVoice.tuneWalkie(liveScope, targetPeer)
        return ok("walkie_tune")
            .put("tuned_scope", scopeName)
            .put("tuned_peer", targetPeer ?: JSONObject.NULL)
            .put("cleared", false)
            .put("foreground", foreground)
    }
}
