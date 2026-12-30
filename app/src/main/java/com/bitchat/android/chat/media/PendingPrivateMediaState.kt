package com.bitchat.android.chat.media

import android.util.Log
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessageType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LegacyPrivateMediaConsentRequest(
    val requestId: String,
    val recipientNickname: String,
    val fileName: String,
    val warning: String
)

/** A file that goes out unencrypted only if the person agrees to exactly this [request]. */
internal data class PendingPrivateMedia(
    val request: LegacyPrivateMediaConsentRequest,
    val conversationID: String,
    val recipientMeshPeerID: String,
    val filePacket: BitchatFilePacket,
    val filePath: String,
    val messageType: BitchatMessageType,
    val transferId: String
)

/** A file for the mesh that is being prepared, or waits for the contact to be ready for it. */
internal data class PendingAutomaticPrivateMedia(
    val requestId: String,
    val conversationID: String,
    val recipientMeshPeerID: String,
    val filePacket: BitchatFilePacket,
    val filePath: String,
    val messageType: BitchatMessageType,
    val transferId: String,
    val allowLegacyFallback: Boolean
)

/**
 * The one private file on its way to the mesh, and the one that waits for consent to go out
 * unencrypted. All of it changes under one lock.
 */
internal class PendingPrivateMediaState {
    private companion object {
        const val TAG = "PendingPrivateMediaState"
    }

    private val pendingConsentLock = Any()
    private val _legacyPrivateMediaConsent = MutableStateFlow<LegacyPrivateMediaConsentRequest?>(null)
    val legacyPrivateMediaConsent: StateFlow<LegacyPrivateMediaConsentRequest?> =
        _legacyPrivateMediaConsent.asStateFlow()

    private var pendingPrivateMedia: PendingPrivateMedia? = null

    private var pendingAutomaticPrivateMedia: PendingAutomaticPrivateMedia? = null
        set(value) {
            field = value
            _waitingConversationID.value = null
        }
    private val _waitingConversationID = MutableStateFlow<String?>(null)

    /** The private chat whose photo, voice note or file waits for a secure connection, if any. */
    val waitingConversationID: StateFlow<String?> = _waitingConversationID.asStateFlow()

    private var evaluatingAutomaticRequestId: String? = null
    private var automaticRetryRequestedFor: String? = null
    private var pendingAutomaticTimeoutRequestId: String? = null

    fun isWaitingToBeSent(filePath: String): Boolean = synchronized(pendingConsentLock) {
        pendingAutomaticPrivateMedia?.filePath == filePath || pendingPrivateMedia?.filePath == filePath
    }

    fun reserveAutomaticPending(pending: PendingAutomaticPrivateMedia): Boolean =
        synchronized(pendingConsentLock) {
            if (pendingAutomaticPrivateMedia != null) return@synchronized false
            pendingAutomaticPrivateMedia = pending
            true
        }

    fun automaticPendingFor(meshPeerID: String): PendingAutomaticPrivateMedia? =
        synchronized(pendingConsentLock) {
            pendingAutomaticPrivateMedia
                ?.takeIf { it.recipientMeshPeerID == meshPeerID }
        }

    fun isCurrent(pending: PendingAutomaticPrivateMedia): Boolean =
        synchronized(pendingConsentLock) {
            pendingAutomaticPrivateMedia?.requestId == pending.requestId
        }

    /**
     * Returns false if [pending] is over, or is being evaluated already; then it is evaluated once
     * more after that.
     */
    fun startEvaluation(pending: PendingAutomaticPrivateMedia): Boolean =
        synchronized(pendingConsentLock) {
            if (pendingAutomaticPrivateMedia?.requestId != pending.requestId) {
                return@synchronized false
            }
            if (evaluatingAutomaticRequestId == pending.requestId) {
                automaticRetryRequestedFor = pending.requestId
                return@synchronized false
            }
            evaluatingAutomaticRequestId = pending.requestId
            true
        }

    /** Returns whether [pending] has to be evaluated once more, which has then started. */
    fun finishEvaluation(pending: PendingAutomaticPrivateMedia): Boolean =
        synchronized(pendingConsentLock) {
            if (evaluatingAutomaticRequestId == pending.requestId) {
                evaluatingAutomaticRequestId = null
            }
            val requested = automaticRetryRequestedFor == pending.requestId &&
                pendingAutomaticPrivateMedia?.requestId == pending.requestId
            if (automaticRetryRequestedFor == pending.requestId) {
                automaticRetryRequestedFor = null
            }
            if (requested) evaluatingAutomaticRequestId = pending.requestId
            requested
        }

    /** Returns true if [pending] starts to wait for the contact now, and so needs a timeout. */
    fun startWaiting(pending: PendingAutomaticPrivateMedia): Boolean =
        synchronized(pendingConsentLock) {
            if (pendingAutomaticPrivateMedia?.requestId != pending.requestId ||
                pendingAutomaticTimeoutRequestId == pending.requestId
            ) return@synchronized false
            pendingAutomaticTimeoutRequestId = pending.requestId
            _waitingConversationID.value = pending.conversationID
            true
        }

    /** Returns false if [pending] was over before its timeout. */
    fun expire(pending: PendingAutomaticPrivateMedia): Boolean =
        synchronized(pendingConsentLock) {
            if (pendingAutomaticPrivateMedia?.requestId != pending.requestId) false
            else {
                pendingAutomaticPrivateMedia = null
                if (automaticRetryRequestedFor == pending.requestId) {
                    automaticRetryRequestedFor = null
                }
                if (pendingAutomaticTimeoutRequestId == pending.requestId) {
                    pendingAutomaticTimeoutRequestId = null
                }
                true
            }
        }

    fun clearAutomaticPending(requestId: String) {
        synchronized(pendingConsentLock) {
            if (pendingAutomaticPrivateMedia?.requestId == requestId) {
                pendingAutomaticPrivateMedia = null
            }
            if (automaticRetryRequestedFor == requestId) automaticRetryRequestedFor = null
            if (pendingAutomaticTimeoutRequestId == requestId) {
                pendingAutomaticTimeoutRequestId = null
            }
        }
    }

    /** Asks for consent, unless another file waits for it already. */
    fun requestConsent(pending: PendingPrivateMedia) {
        synchronized(pendingConsentLock) {
            if (pendingPrivateMedia != null) {
                Log.w(TAG, "A legacy private-media consent prompt is already pending")
                return
            }
            pendingPrivateMedia = pending
            _legacyPrivateMediaConsent.value = pending.request
        }
    }

    /** Hands over the file that waits for this consent, which then cannot be used again. */
    fun consumePendingConsent(requestId: String): PendingPrivateMedia? {
        return synchronized(pendingConsentLock) {
            val pending = pendingPrivateMedia
            if (pending?.request?.requestId != requestId) return@synchronized null
            pendingPrivateMedia = null
            _legacyPrivateMediaConsent.value = null
            pending
        }
    }

    fun clear() {
        synchronized(pendingConsentLock) {
            pendingPrivateMedia = null
            pendingAutomaticPrivateMedia = null
            evaluatingAutomaticRequestId = null
            automaticRetryRequestedFor = null
            pendingAutomaticTimeoutRequestId = null
            _legacyPrivateMediaConsent.value = null
        }
    }
}
