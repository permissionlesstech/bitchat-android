package com.bitchat.android.ui

import com.bitchat.android.services.AppStateStore
import com.bitchat.android.model.DeliveryStatus
import android.net.Uri
import android.util.Log
import com.bitchat.android.R
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.media.remote.InternetMediaSender
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.WalkiePttPayload
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.OutgoingMediaFileName
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.mesh.PrivateMediaPreparation
import com.bitchat.android.nostr.AccountNostrConversations
import com.bitchat.android.services.ContactDirectory
import java.util.Date
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LegacyPrivateMediaConsentRequest(
    val requestId: String,
    val recipientNickname: String,
    val fileName: String,
    val warning: String
)

/**
 * Handles media file sending operations (voice notes, images, generic files)
 * Separated from ChatViewModel for better separation of concerns
 */
class MediaSendingManager(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val scope: CoroutineScope,
    private val internetMedia: InternetMediaSender,
    /** Resolves localized notices shown in the conversation, e.g. `Context::getString`. */
    private val getString: (Int) -> String,
    private val mediaWorkDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Turns a picked image into a downscaled app-private file path, or null if unreadable. */
    private val prepareImage: (Uri) -> String? = { null },
    private val getMeshService: () -> MeshService
) {
    // Helper to get current mesh service (may change after panic clear)
    private val meshService: MeshService
        get() = getMeshService()
    companion object {
        private const val TAG = "MediaSendingManager"
        private const val MAX_FILE_SIZE = com.bitchat.android.util.AppConstants.Media.MAX_FILE_SIZE_BYTES
        internal const val PENDING_PRIVATE_MEDIA_TIMEOUT_MS = 15_000L
        private const val MAX_IMAGES_PER_PICK = com.bitchat.android.util.AppConstants.Media.MAX_IMAGES_PER_PICK
        private val PICKED_FILE_PREFIX = Regex("^send_\\d+_(?=.)")
    }

    // Track in-flight transfer progress: transferId -> messageId and reverse
    private val transferMessageMap = mutableMapOf<String, String>()
    private val messageTransferMap = mutableMapOf<String, String>()

    /** Failed messages being sent again, by file path, until their replacement is on screen. */
    private val retriedMessages = mutableMapOf<String, BitchatMessage>()

    /** The files whose retry is running right now, so that a double tap sends one copy. */
    private val runningRetries = mutableSetOf<String>()
    private val pendingConsentLock = Any()
    private val _legacyPrivateMediaConsent = MutableStateFlow<LegacyPrivateMediaConsentRequest?>(null)
    val legacyPrivateMediaConsent: StateFlow<LegacyPrivateMediaConsentRequest?> =
        _legacyPrivateMediaConsent.asStateFlow()

    private data class PendingPrivateMedia(
        val request: LegacyPrivateMediaConsentRequest,
        val conversationID: String,
        val recipientMeshPeerID: String,
        val filePacket: BitchatFilePacket,
        val filePath: String,
        val messageType: BitchatMessageType,
        val transferId: String
    )

    private var pendingPrivateMedia: PendingPrivateMedia? = null
        set(value) {
            field = value
            refreshPrivateMediaSlot()
        }

    private data class PendingAutomaticPrivateMedia(
        val requestId: String,
        val conversationID: String,
        val recipientMeshPeerID: String,
        val filePacket: BitchatFilePacket,
        val filePath: String,
        val messageType: BitchatMessageType,
        val transferId: String,
        val allowLegacyFallback: Boolean
    )

    private var pendingAutomaticPrivateMedia: PendingAutomaticPrivateMedia? = null
        set(value) {
            field = value
            refreshPrivateMediaSlot()
        }
    private var evaluatingAutomaticRequestId: String? = null
    private var automaticRetryRequestedFor: String? = null
    private var pendingAutomaticTimeoutRequestId: String? = null

    // True while a private send holds the single secure-send slot or waits on
    // legacy consent. Picked-image batches wait on this instead of failing.
    private val privateMediaSlotBusy = MutableStateFlow(false)

    // Parent of queued picked-image batches so panic can cancel them, and a lock
    // so a second pick waits for the first batch instead of interleaving with it.
    private val imageBatchJobs = SupervisorJob(scope.coroutineContext[Job])
    private val imageBatchLock = Mutex()

    private fun refreshPrivateMediaSlot() {
        privateMediaSlotBusy.value = pendingAutomaticPrivateMedia != null || pendingPrivateMedia != null
    }

    /**
     * Enforce the send-size cap with a user-visible failure posted to the
     * conversation the user is sending from. Returns true if the file is
     * oversized and the send was aborted.
     */
    private fun rejectIfOversized(
        file: java.io.File,
        toPeerIDOrNull: String?,
        channelOrNull: String?
    ): Boolean {
        val size = file.length()
        if (size <= MAX_FILE_SIZE) return false
        Log.e(TAG, "❌ File too large: $size bytes (max: $MAX_FILE_SIZE)")
        val sizeMb = size / (1024 * 1024)
        val maxMb = MAX_FILE_SIZE / (1024 * 1024)
        val text = getString(R.string.file_too_large_to_send).format(file.name, sizeMb, maxMb)
        addMediaSendNotice(toPeerIDOrNull, channelOrNull, text)
        return true
    }

    /** Post a user-visible media send notice to the conversation the user is sending from. */
    private fun addMediaSendNotice(toPeerIDOrNull: String?, channelOrNull: String?, text: String) {
        when {
            toPeerIDOrNull != null -> {
                val sys = BitchatMessage(
                    sender = "system",
                    content = text,
                    timestamp = Date(),
                    isRelay = false
                )
                messageManager.addPrivateMessageNoUnread(toPeerIDOrNull, sys)
            }
            channelOrNull != null -> {
                val sys = BitchatMessage(
                    sender = "system",
                    content = text,
                    timestamp = Date(),
                    isRelay = false
                )
                messageManager.addChannelMessage(channelOrNull, sys)
            }
            else -> messageManager.addSystemMessage(text)
        }
    }

    fun sendVoiceNote(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        filePath: String,
        walkieOptions: WalkieMediaSendOptions? = null
    ) =
        sendFile(toPeerIDOrNull, channelOrNull, filePath, ::voiceNoteNameAndType, walkieOptions)

    fun sendImageNote(toPeerIDOrNull: String?, channelOrNull: String?, filePath: String) =
        sendFile(toPeerIDOrNull, channelOrNull, filePath, ::imageNameAndType)

    fun sendFileNote(toPeerIDOrNull: String?, channelOrNull: String?, filePath: String) =
        sendFile(toPeerIDOrNull, channelOrNull, filePath, ::fileNameAndType)

    private fun voiceNoteNameAndType(file: java.io.File) =
        LiveVoiceManager.outgoingVoiceNoteName(file.name) to "audio/mp4"

    @Suppress("UNUSED_PARAMETER")
    private fun imageNameAndType(file: java.io.File) = OutgoingMediaFileName.image() to "image/jpeg"

    // The file picker stores its copy as send_<timestamp>_<original name>.
    private fun fileNameAndType(file: java.io.File) =
        file.name.replace(PICKED_FILE_PREFIX, "") to FileUtils.getMimeTypeFromExtension(file.name)

    /**
     * Sends a failed private photo, voice note or file again, unless it arrived after all or is
     * already being sent. Over the internet it keeps its place and ID, so a recipient who did get
     * it does not see it twice. Over the mesh it goes out as a new message that replaces the
     * failed one, because there the ID belongs to the transfer.
     */
    fun retryFailed(message: BitchatMessage, conversationPeerID: String) {
        val filePath = message.content.trim()
        if (isWaitingToBeSent(filePath)) return
        synchronized(retriedMessages) {
            if (!runningRetries.add(filePath)) return
            retriedMessages[filePath] = message
        }
        scope.launch {
            try {
                if (!AppStateStore.isFailedPrivateMessage(message.id)) return@launch
                val exists = withContext(mediaWorkDispatcher) { java.io.File(filePath).isFile }
                if (!exists) {
                    addPrivateMediaSystemMessage(
                        conversationPeerID, getString(R.string.media_retry_file_gone)
                    )
                    return@launch
                }
                val retryWalkieOptions = if (
                    GroupIds.isGroup(conversationPeerID) && message.type == BitchatMessageType.Audio
                ) {
                    val burstIDHex = LiveVoiceManager.burstIDFromVoiceFileName(java.io.File(filePath).name)
                    WalkieMediaSendOptions(
                        // Explicitly clear FLAG_AUTOPLAY_PTT on retry so stale retried walkie clips
                        // never fall back to filename heuristics and autoplay hours later.
                        walkiePtt = burstIDHex?.let {
                            WalkiePttPayload.fromBurstIdHex(it, flags = WalkiePttPayload.FLAG_IS_FINAL)
                        },
                        streamedLiveOverMesh = false
                    )
                } else {
                    null
                }
                readAndSend(
                    conversationPeerID,
                    null,
                    filePath,
                    when (message.type) {
                        BitchatMessageType.Image -> ::imageNameAndType
                        BitchatMessageType.Audio -> ::voiceNoteNameAndType
                        else -> ::fileNameAndType
                    },
                    retryWalkieOptions
                )
            } finally {
                val isWaiting = isWaitingToBeSent(filePath)
                synchronized(retriedMessages) {
                    runningRetries.remove(filePath)
                    // A send that waits for the contact still has to replace the failed message.
                    if (!isWaiting) retriedMessages.remove(filePath)
                }
            }
        }
    }

    private fun isWaitingToBeSent(filePath: String): Boolean = synchronized(pendingConsentLock) {
        pendingAutomaticPrivateMedia?.filePath == filePath || pendingPrivateMedia?.filePath == filePath
    }

    private fun sendFile(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        filePath: String,
        nameAndMimeType: (java.io.File) -> Pair<String, String>,
        walkieOptions: WalkieMediaSendOptions? = null
    ) {
        scope.launch {
            readAndSend(toPeerIDOrNull, channelOrNull, filePath, nameAndMimeType, walkieOptions)
        }
    }

    /**
     * Send images picked together in one picker session, one after another in
     * pick order. Each image is downscaled just before it is sent so the first
     * one goes out without waiting for the rest. A private image waits for the
     * previous one's secure send (handshake or legacy consent) to resolve
     * instead of being refused as "another secure media send is still pending".
     */
    fun sendPickedImages(toPeerIDOrNull: String?, channelOrNull: String?, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val accepted = uris.take(MAX_IMAGES_PER_PICK)
        if (uris.size > accepted.size) {
            addMediaSendNotice(
                toPeerIDOrNull,
                channelOrNull,
                "only the first ${accepted.size} of ${uris.size} photos will be sent (max $MAX_IMAGES_PER_PICK at a time)"
            )
        }
        scope.launch(imageBatchJobs) {
            imageBatchLock.withLock {
                accepted.forEachIndexed { index, uri ->
                    currentCoroutineContext().ensureActive()
                    val filePath = try {
                        withContext(mediaWorkDispatcher) {
                            val prepared = prepareImage(uri)
                            // A panic wipe can cancel this job while the decode is still running,
                            // so drop the output instead of leaving the photo on disk afterwards.
                            if (prepared != null && !isActive) {
                                java.io.File(prepared).delete()
                            }
                            prepared
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Picked image preparation failed: ${e.message}", e)
                        null
                    }
                    if (filePath.isNullOrBlank()) {
                        addMediaSendNotice(
                            toPeerIDOrNull,
                            channelOrNull,
                            "cannot send photo ${index + 1} of ${accepted.size}: it could not be read"
                        )
                        return@forEachIndexed
                    }
                    readAndSend(
                        toPeerIDOrNull,
                        channelOrNull,
                        filePath,
                        ::imageNameAndType,
                        waitForPrivateMediaSlot = true
                    )
                }
            }
        }
    }

    private suspend fun readAndSend(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        filePath: String,
        nameAndMimeType: (java.io.File) -> Pair<String, String>,
        walkieOptions: WalkieMediaSendOptions? = null,
        waitForPrivateMediaSlot: Boolean = false
    ) {
        try {
            val filePacket = withContext(mediaWorkDispatcher) {
                val file = java.io.File(filePath)
                if (!file.exists()) {
                    Log.e(TAG, "Media file does not exist")
                    return@withContext null
                }
                if (rejectIfOversized(file, toPeerIDOrNull, channelOrNull)) {
                    return@withContext null
                }
                val (fileName, mimeType) = nameAndMimeType(file)
                BitchatFilePacket(
                    fileName = fileName,
                    fileSize = file.length(),
                    mimeType = mimeType,
                    content = file.readBytes()
                )
            } ?: return

            val messageType = FileUtils.messageTypeForMime(filePacket.mimeType)
            if (toPeerIDOrNull != null) {
                sendPrivateFile(
                    toPeerIDOrNull,
                    filePacket,
                    filePath,
                    messageType,
                    walkieOptions,
                    waitForPrivateMediaSlot
                )
            } else {
                sendPublicFile(channelOrNull, filePacket, filePath, messageType)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Media send failed: ${e.message}", e)
        }
    }

    /**
     * Send a file privately (encrypted): over the mesh if the contact is there, otherwise over the
     * internet if private messages reach them that way.
     */
    private suspend fun sendPrivateFile(
        toPeerID: String,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType,
        walkieOptions: WalkieMediaSendOptions? = null,
        waitForPrivateMediaSlot: Boolean = false
    ) {
        if (GroupIds.isGroup(toPeerID)) {
            sendGroupFile(toPeerID, filePacket, filePath, messageType, walkieOptions)
            return
        }
        val recipient = PrivateMediaRecipientResolver.resolve(toPeerID, meshService)
        if (!isOnMesh(recipient?.meshPeerID) &&
            AccountNostrConversations.isStandardNip17Plaintext(toPeerID)
        ) {
            addPrivateMediaSystemMessage(
                toPeerID,
                getString(R.string.private_media_unsupported_standard_nostr)
            )
            return
        }
        if (!isOnMesh(recipient?.meshPeerID) &&
            sendOverInternet(toPeerID, filePacket, filePath, messageType)
        ) return
        if (recipient == null) {
            addPrivateMediaSystemMessage(
                toPeerID,
                "Private media was not sent because this contact is neither nearby nor reachable over the internet."
            )
            return
        }

        val payload = withContext(mediaWorkDispatcher) { filePacket.encode() }
            ?: run {
                Log.e(TAG, "Failed to encode file packet for private send")
                return
            }

        val transferId = withContext(mediaWorkDispatcher) {
            sha256Hex(payload)
        }

        val pending = PendingAutomaticPrivateMedia(
            requestId = UUID.randomUUID().toString(),
            conversationID = recipient.conversationID,
            recipientMeshPeerID = recipient.meshPeerID,
            filePacket = filePacket,
            filePath = filePath,
            messageType = messageType,
            transferId = transferId,
            allowLegacyFallback = false
        )
        if (waitForPrivateMediaSlot) {
            reserveAutomaticPendingWhenFree(pending)
        } else if (!reserveAutomaticPending(pending)) {
            addPrivateMediaSystemMessage(
                recipient.conversationID,
                "Private media was not sent because another secure media send is still pending."
            )
            return
        }
        evaluateAutomaticPending(pending)
    }

    /** Media in a group always goes over the internet; the group carries a reference to it. */
    private suspend fun sendGroupFile(
        conversationID: String,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType,
        walkieOptions: WalkieMediaSendOptions? = null
    ) {
        if (!sendOverInternet(conversationID, filePacket, filePath, messageType, walkieOptions)) {
            // We left the group in the meantime, so what was recorded or picked is for nobody any more.
            withContext(mediaWorkDispatcher) { java.io.File(filePath).delete() }
        }
    }

    private fun isOnMesh(meshPeerID: String?): Boolean = meshPeerID != null &&
        runCatching { meshService.getPeerInfo(meshPeerID)?.isConnected }.getOrNull() == true

    /** Returns false if the internet is no route to this contact, so the caller has to report it. */
    private suspend fun sendOverInternet(
        peerID: String,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType,
        walkieOptions: WalkieMediaSendOptions? = null
    ): Boolean {
        if (!internetMedia.canReach(peerID)) return false
        val rejectionReason = internetMedia.rejectionReason(filePacket)
        if (rejectionReason != null) {
            addPrivateMediaSystemMessage(peerID, "Private media was not sent: $rejectionReason")
            return true
        }
        val recipientNickname = runCatching { ContactDirectory.resolve(peerID).displayName }.getOrNull()
        // Sent as an ordinary private message, so this ID is the one the recipient knows it by. A
        // retry of one sent this way keeps its ID, so a recipient who did get it sees it once.
        val messageID = synchronized(retriedMessages) { retriedMessages[filePath] }
            ?.takeIf { it.wireMessageID == it.id }
            ?.id
            ?: newMessageID()
        addPrivateMediaEcho(
            peerID, recipientNickname, filePath, messageType,
            id = messageID,
            wireMessageID = messageID
        ) ?: return true
        if (walkieOptions != null) {
            internetMedia.send(peerID, recipientNickname.orEmpty(), messageID, filePacket, walkieOptions)
        } else {
            internetMedia.send(peerID, recipientNickname.orEmpty(), messageID, filePacket)
        }
        return true
    }

    /**
     * A mesh send that has not started yet moves to the internet if the contact left the mesh in
     * the meantime. While they are still there, a failed mesh send stays failed.
     */
    private suspend fun fallBackToInternet(pending: PendingAutomaticPrivateMedia): Boolean =
        !isOnMesh(pending.recipientMeshPeerID) && sendOverInternet(
            pending.conversationID,
            pending.filePacket,
            pending.filePath,
            pending.messageType
        )

    /**
     * Consume consent exactly once, then re-run policy and final-packet
     * admission. A capability pin appearing while the dialog was open upgrades
     * this send to encrypted rather than forcing the legacy path.
     */
    fun approveLegacyPrivateMedia(requestId: String) {
        scope.launch {
            approveLegacyPrivateMediaAsync(requestId)
        }
    }

    private suspend fun approveLegacyPrivateMediaAsync(requestId: String) {
        // Consume the consent and reserve the send slot under one lock hold, so a
        // queued picked image cannot take the slot in between and reorder the batch.
        var rejected: PendingPrivateMedia? = null
        val automatic = synchronized(pendingConsentLock) {
            val pending = pendingPrivateMedia
            if (pending?.request?.requestId != requestId) return@synchronized null
            if (pendingAutomaticPrivateMedia != null) {
                pendingPrivateMedia = null
                _legacyPrivateMediaConsent.value = null
                rejected = pending
                return@synchronized null
            }
            val next = PendingAutomaticPrivateMedia(
                requestId = UUID.randomUUID().toString(),
                conversationID = pending.conversationID,
                recipientMeshPeerID = pending.recipientMeshPeerID,
                filePacket = pending.filePacket,
                filePath = pending.filePath,
                messageType = pending.messageType,
                transferId = pending.transferId,
                allowLegacyFallback = true
            )
            // Set the automatic slot first so the busy flag never reads free.
            pendingAutomaticPrivateMedia = next
            pendingPrivateMedia = null
            _legacyPrivateMediaConsent.value = null
            next
        }
        if (automatic == null) {
            rejected?.let {
                addPrivateMediaSystemMessage(
                    it.conversationID,
                    "Private media was not sent because another secure media send is still pending."
                )
            }
            return
        }
        evaluateAutomaticPending(automatic)
    }

    fun cancelLegacyPrivateMedia(requestId: String) {
        consumePendingConsent(requestId)
    }

    fun clearPendingPrivateMediaConsent() {
        // Queued picked images must not be sent after panic or to the fresh identity.
        imageBatchJobs.cancelChildren()
        synchronized(pendingConsentLock) {
            pendingPrivateMedia = null
            pendingAutomaticPrivateMedia = null
            evaluatingAutomaticRequestId = null
            automaticRetryRequestedFor = null
            pendingAutomaticTimeoutRequestId = null
            _legacyPrivateMediaConsent.value = null
        }
        synchronized(retriedMessages) { retriedMessages.clear() }
    }

    /** Retry the exact first-send intent after peer-state proof or watchdog resolution. */
    fun retryPendingPrivateMedia(peerID: String) {
        scope.launch { retryPendingPrivateMediaOnScope(peerID) }
    }

    private suspend fun retryPendingPrivateMediaOnScope(peerID: String) {
        val pending = synchronized(pendingConsentLock) {
            pendingAutomaticPrivateMedia
                ?.takeIf { it.recipientMeshPeerID == peerID }
        } ?: return
        evaluateAutomaticPending(pending)
    }

    private suspend fun evaluateAutomaticPending(pending: PendingAutomaticPrivateMedia) {
        val acquired = synchronized(pendingConsentLock) {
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
        if (!acquired) return

        while (true) {
            val preparation = try {
                withContext(mediaWorkDispatcher) {
                    meshService.prepareFilePrivate(
                        recipientPeerID = pending.recipientMeshPeerID,
                        file = pending.filePacket,
                        transferId = pending.transferId,
                        allowLegacyFallback = pending.allowLegacyFallback
                    )
                }
            } catch (error: Exception) {
                PrivateMediaPreparation.Rejected(
                    error.message ?: "Secure private-media preparation failed"
                )
            }
            val stillCurrent = synchronized(pendingConsentLock) {
                pendingAutomaticPrivateMedia?.requestId == pending.requestId
            }
            if (stillCurrent) handlePrivatePreparation(preparation, pending)

            val rerun = synchronized(pendingConsentLock) {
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
            if (!rerun) return
        }
    }

    private suspend fun handlePrivatePreparation(
        preparation: PrivateMediaPreparation,
        pending: PendingAutomaticPrivateMedia
    ) {
        when (preparation) {
            is PrivateMediaPreparation.Ready -> {
                clearAutomaticPending(pending.requestId)
                commitPreparedPrivateFile(
                    preparation,
                    pending.conversationID,
                    pending.recipientMeshPeerID,
                    pending.filePath,
                    pending.messageType,
                    pending.transferId
                )
            }

            is PrivateMediaPreparation.RequiresLegacyConsent -> {
                if (pending.allowLegacyFallback) {
                    clearAutomaticPending(pending.requestId)
                    Log.w(TAG, "Legacy consent was consumed but policy still requested consent; send aborted")
                    addPrivateMediaSystemMessage(
                        pending.conversationID,
                        "Private media was not sent because its security policy changed."
                    )
                    return
                }
                val nickname = try {
                    meshService.getPeerNicknames()[pending.recipientMeshPeerID]
                } catch (_: Exception) {
                    null
                } ?: getString(R.string.unknown)
                val request = LegacyPrivateMediaConsentRequest(
                    requestId = UUID.randomUUID().toString(),
                    recipientNickname = nickname,
                    fileName = pending.filePacket.fileName,
                    warning = preparation.warning
                )
                // Hand the slot from the automatic send to the consent prompt in one
                // step so a queued picked image cannot slip in between.
                synchronized(pendingConsentLock) {
                    clearAutomaticPending(pending.requestId)
                    if (pendingPrivateMedia != null) {
                        Log.w(TAG, "A legacy private-media consent prompt is already pending")
                        return
                    }
                    pendingPrivateMedia = PendingPrivateMedia(
                        request,
                        pending.conversationID,
                        pending.recipientMeshPeerID,
                        pending.filePacket,
                        pending.filePath,
                        pending.messageType,
                        pending.transferId
                    )
                    _legacyPrivateMediaConsent.value = request
                }
            }

            PrivateMediaPreparation.NeedsHandshake -> {
                ensureAutomaticPendingTimeout(pending)
                Log.d(TAG, "Private media needs a Noise handshake; retaining first-send intent")
                try {
                    meshService.initiateNoiseHandshake(pending.recipientMeshPeerID)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not initiate private-media Noise handshake: ${e.message}")
                }
            }

            PrivateMediaPreparation.AwaitingPeerState -> {
                ensureAutomaticPendingTimeout(pending)
                Log.d(TAG, "Private media is waiting for authenticated peer state; first-send intent retained")
            }

            is PrivateMediaPreparation.Rejected -> {
                clearAutomaticPending(pending.requestId)
                if (fallBackToInternet(pending)) return
                Log.w(TAG, "Private media not sent: ${preparation.reason}")
                addPrivateMediaSystemMessage(
                    pending.conversationID,
                    "Private media was not sent: ${preparation.reason}"
                )
            }
        }
    }

    private fun reserveAutomaticPending(pending: PendingAutomaticPrivateMedia): Boolean =
        synchronized(pendingConsentLock) {
            if (pendingAutomaticPrivateMedia != null) return@synchronized false
            pendingAutomaticPrivateMedia = pending
            true
        }

    /**
     * Wait until no private send holds the slot or waits on legacy consent,
     * then reserve it. Check and reservation share the lock, so a concurrent
     * single send cannot slip in between.
     */
    private suspend fun reserveAutomaticPendingWhenFree(pending: PendingAutomaticPrivateMedia) {
        while (true) {
            privateMediaSlotBusy.first { busy -> !busy }
            val reserved = synchronized(pendingConsentLock) {
                if (pendingAutomaticPrivateMedia != null || pendingPrivateMedia != null) {
                    return@synchronized false
                }
                pendingAutomaticPrivateMedia = pending
                true
            }
            if (reserved) return
        }
    }

    private fun ensureAutomaticPendingTimeout(pending: PendingAutomaticPrivateMedia) {
        val shouldStart = synchronized(pendingConsentLock) {
            if (pendingAutomaticPrivateMedia?.requestId != pending.requestId ||
                pendingAutomaticTimeoutRequestId == pending.requestId
            ) return@synchronized false
            pendingAutomaticTimeoutRequestId = pending.requestId
            true
        }
        if (!shouldStart) return
        scope.launch {
            delay(PENDING_PRIVATE_MEDIA_TIMEOUT_MS)
            val expired = synchronized(pendingConsentLock) {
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
            if (expired && !fallBackToInternet(pending)) {
                addPrivateMediaSystemMessage(
                    pending.conversationID,
                    "Private media was not sent because secure session setup timed out."
                )
            }
        }
    }

    private fun clearAutomaticPending(requestId: String) {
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

    private fun addPrivateMediaSystemMessage(peerID: String, text: String) {
        messageManager.addPrivateMessageNoUnread(
            peerID,
            BitchatMessage(
                sender = "system",
                content = text,
                timestamp = Date(),
                isRelay = false,
                isPrivate = true,
                senderPeerID = peerID
            )
        )
    }

    private fun consumePendingConsent(requestId: String): PendingPrivateMedia? {
        return synchronized(pendingConsentLock) {
            val pending = pendingPrivateMedia
            if (pending?.request?.requestId != requestId) return@synchronized null
            pendingPrivateMedia = null
            _legacyPrivateMediaConsent.value = null
            pending
        }
    }

    private suspend fun commitPreparedPrivateFile(
        preparation: PrivateMediaPreparation.Ready,
        conversationID: String,
        recipientMeshPeerID: String,
        filePath: String,
        messageType: BitchatMessageType,
        transferId: String
    ) {
        if (preparation.transfer.transferId != transferId) {
            Log.e(TAG, "Prepared private-media transfer ID changed; send aborted")
            return
        }

        val recipientNickname = try {
            meshService.getPeerNicknames()[recipientMeshPeerID]
        } catch (_: Exception) {
            null
        }
        // Preparation already built and admitted the exact final packet. Map
        // progress before commit so the first asynchronous event cannot race us.
        val messageID =
            addPrivateMediaEcho(
                conversationID, recipientNickname, filePath, messageType,
                // The ID the recipient knows the file by, when it has one, so its delivery
                // receipt and reactions find this copy.
                id = preparation.transfer.messageID ?: newMessageID()
            ) ?: return
        synchronized(transferMessageMap) {
            transferMessageMap[transferId] = messageID
            messageTransferMap[messageID] = transferId
        }
        if (!preparation.transfer.commit()) {
            synchronized(transferMessageMap) {
                transferMessageMap.remove(transferId)
                messageTransferMap.remove(messageID)
            }
            messageManager.updateMessageDeliveryStatus(
                messageID,
                com.bitchat.android.model.DeliveryStatus.Failed(
                    "Prepared transfer could not be committed"
                )
            )
            Log.w(TAG, "Prepared private-media commit failed; local echo marked failed")
            addPrivateMediaSystemMessage(
                conversationID,
                "Private media was not sent because the prepared transfer could not be committed."
            )
            return
        }
    }

    private fun newMessageID(): String = UUID.randomUUID().toString().uppercase()

    /**
     * Adds the sender's own copy with progress at zero. Returns its ID, or null if it is not to be
     * sent: after reporting why, or because the failed message a retry replaces arrived after all
     * or was deleted in the meantime.
     */
    private suspend fun addPrivateMediaEcho(
        conversationID: String,
        recipientNickname: String?,
        filePath: String,
        messageType: BitchatMessageType,
        id: String,
        wireMessageID: String? = null
    ): String? {
        val retried = synchronized(retriedMessages) { retriedMessages.remove(filePath) }
        // Taken only now: a send can wait for the contact, and the failed message may have
        // arrived, been deleted or been retried by another tap meanwhile.
        if (retried != null && !messageManager.claimFailedPrivateMessage(retried.id)) return null
        if (retried?.id == id) {
            // The same ID, as a voice note's mesh send has, so it is sent again in its place.
            messageManager.updateMessageDeliveryStatus(id, DeliveryStatus.PartiallyDelivered(0, 100))
            return id
        }
        val message = BitchatMessage(
            id = id,
            sender = state.getNicknameValue(),
            content = filePath,
            type = messageType,
            timestamp = Date(),
            isRelay = false,
            isPrivate = true,
            recipientNickname = recipientNickname,
            senderPeerID = meshService.myPeerID,
            wireMessageID = wireMessageID
        )
        if (!messageManager.addPrivateMessageDurably(conversationID, message, forceRead = true)) {
            retried?.let {
                messageManager.updateMessageDeliveryStatus(it.id, DeliveryStatus.Failed("Not sent"))
            }
            Log.e(TAG, "Private-media message could not be persisted; send aborted")
            addPrivateMediaSystemMessage(
                conversationID,
                "Private media was not sent because the conversation could not be saved."
            )
            return null
        }
        retried?.let { messageManager.removeMessageById(it.id) }
        messageManager.updateMessageDeliveryStatus(
            message.id,
            com.bitchat.android.model.DeliveryStatus.PartiallyDelivered(0, 100)
        )
        return message.id
    }

    /**
     * Send a file publicly (broadcast or channel)
     */
    private suspend fun sendPublicFile(
        channelOrNull: String?,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType
    ) {
        if (!channelOrNull.isNullOrBlank()) {
            if (channelManager.refuseSendIfPasswordProtected(channelOrNull)) return
            if (channelOrNull !in state.getJoinedChannelsValue()) {
                // Left while the file was being prepared, so it is for nobody any more.
                withContext(mediaWorkDispatcher) { java.io.File(filePath).delete() }
                return
            }
        }

        val payload = withContext(mediaWorkDispatcher) { filePacket.encode() }
            ?: run {
                Log.e(TAG, "Failed to encode file packet for broadcast send")
                return
            }

        val transferId = withContext(mediaWorkDispatcher) {
            sha256Hex(payload)
        }

        val message = BitchatMessage(
            id = java.util.UUID.randomUUID().toString().uppercase(), // Generate unique ID for each message
            sender = state.getNicknameValue() ?: meshService.myPeerID,
            content = filePath,
            type = messageType,
            timestamp = Date(),
            isRelay = false,
            senderPeerID = meshService.myPeerID,
            channel = channelOrNull
        )
        
        if (!channelOrNull.isNullOrBlank()) {
            channelManager.addChannelMessage(channelOrNull, message, meshService.myPeerID)
        } else {
            messageManager.addMessage(message)
        }
        
        synchronized(transferMessageMap) {
            transferMessageMap[transferId] = message.id
            messageTransferMap[message.id] = transferId
        }
        
        // Seed progress so animations start immediately
        messageManager.updateMessageDeliveryStatus(
            message.id,
            com.bitchat.android.model.DeliveryStatus.PartiallyDelivered(0, 100)
        )
        
        withContext(mediaWorkDispatcher) {
            meshService.sendFileBroadcast(filePacket)
        }
    }

    /**
     * Cancel a media transfer by message ID
     */
    fun cancelMediaSend(messageId: String) {
        val transferId = synchronized(transferMessageMap) { messageTransferMap[messageId] }
        val cancelled = if (transferId != null) {
            meshService.cancelFileTransfer(transferId)
        } else {
            internetMedia.cancel(messageId)
        }
        if (!cancelled) return

        // Try to remove cached local file for this message (if any)
        runCatching { findMessagePathById(messageId)?.let { java.io.File(it).delete() } }

        // Remove the message from chat upon explicit cancel
        messageManager.removeMessageById(messageId)
        if (transferId != null) {
            synchronized(transferMessageMap) {
                transferMessageMap.remove(transferId)
                messageTransferMap.remove(messageId)
            }
        }
    }

    private fun findMessagePathById(messageId: String): String? {
        // Search main timeline
        state.getMessagesValue().firstOrNull { it.id == messageId }?.content?.let { return it }
        // Search private chats
        state.getPrivateChatsValue().values.forEach { list ->
            list.firstOrNull { it.id == messageId }?.content?.let { return it }
        }
        // Search channel messages
        state.getChannelMessagesValue().values.forEach { list ->
            list.firstOrNull { it.id == messageId }?.content?.let { return it }
        }
        return null
    }

    /**
     * Update progress for a transfer
     */
    fun updateTransferProgress(transferId: String, messageId: String) {
        synchronized(transferMessageMap) {
            transferMessageMap[transferId] = messageId
            messageTransferMap[messageId] = transferId
        }
    }

    /**
     * Handle transfer progress events
     */
    fun handleTransferProgressEvent(evt: com.bitchat.android.mesh.TransferProgressEvent) {
        val msgId = synchronized(transferMessageMap) { transferMessageMap[evt.transferId] }
        if (msgId != null) {
            if (evt.failed) {
                messageManager.updateMessageDeliveryStatus(
                    msgId,
                    com.bitchat.android.model.DeliveryStatus.Failed("transfer could not be sent")
                )
                synchronized(transferMessageMap) {
                    val msgIdRemoved = transferMessageMap.remove(evt.transferId)
                    if (msgIdRemoved != null) messageTransferMap.remove(msgIdRemoved)
                }
            } else if (evt.completed) {
                messageManager.updateMessageDeliveryStatus(
                    msgId,
                    com.bitchat.android.model.DeliveryStatus.Delivered(to = "mesh", at = java.util.Date())
                )
                synchronized(transferMessageMap) {
                    val msgIdRemoved = transferMessageMap.remove(evt.transferId)
                    if (msgIdRemoved != null) messageTransferMap.remove(msgIdRemoved)
                }
            } else {
                messageManager.updateMessageDeliveryStatus(
                    msgId,
                    com.bitchat.android.model.DeliveryStatus.PartiallyDelivered(evt.sent, evt.total)
                )
            }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(bytes)
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        bytes.size.toString(16)
    }
}
