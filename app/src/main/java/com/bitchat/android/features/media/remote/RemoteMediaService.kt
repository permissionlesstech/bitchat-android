package com.bitchat.android.features.media.remote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.annotation.StringRes
import com.bitchat.android.R
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.media.remote.RemoteMediaException.Reason
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.WalkiePttPayload
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.RemoteMediaReference
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.services.MessageRouter.InternetSendResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Progress of fetching one received file. A message without a state has not been asked for. */
sealed interface RemoteMediaLoad {
    data object Loading : RemoteMediaLoad
    data class Failed(@param:StringRes val messageRes: Int) : RemoteMediaLoad
}

/** The part of private groups that sending media to them needs. */
interface GroupMediaRoute {
    fun isMember(conversationID: String): Boolean

    /**
     * Sends [content] as the message [messageID], which the conversation already shows, and keeps
     * its delivery status current. Returns false if the group cannot be sent to.
     */
    suspend fun send(
        conversationID: String,
        messageID: String,
        content: String,
        walkiePtt: WalkiePttPayload? = null
    ): Boolean
}

/**
 * Photos and voice notes for contacts that are only reachable over the internet, and voice notes
 * for private groups.
 *
 * Nostr relays do not carry files, so the sender encrypts the file, uploads it to a public server
 * and sends a [RemoteMediaReference] through the ordinary private-message path. The receiver
 * downloads and decrypts it, then replaces the reference in the message with the local file. From
 * then on the message is the same as one received over the mesh.
 *
 * Owned by the process, so transfers outlive the activity.
 */
class RemoteMediaService internal constructor(
    private val context: Context,
    private val blossom: BlossomClient,
    private val router: () -> MessageRouter?,
    private val isTrustedSender: (peerID: String) -> Boolean,
    private val scope: CoroutineScope,
    private val groups: GroupMediaRoute
) : InternetMediaSender {

    private class Upload(val peerID: String, val job: Job)

    private val uploads = ConcurrentHashMap<String, Upload>()
    private val downloads = ConcurrentHashMap<String, Job>()

    private val _loads = MutableStateFlow<Map<String, RemoteMediaLoad>>(emptyMap())
    /** Downloads by message ID. */
    val loads: StateFlow<Map<String, RemoteMediaLoad>> = _loads.asStateFlow()

    // Sending

    override fun canReach(peerID: String): Boolean =
        if (GroupIds.isGroup(peerID)) groups.isMember(peerID) else runCatching { router()?.canReachOverInternet(peerID) }.getOrNull() == true

    override fun rejectionReason(file: BitchatFilePacket): String? {
        val isSupportedType = file.mimeType.startsWith("image/", ignoreCase = true) ||
            file.mimeType.startsWith("audio/", ignoreCase = true)
        val reason = when {
            !isSupportedType -> Reason.UNSUPPORTED_TYPE
            file.content.size > RemoteMediaReference.MAX_PLAINTEXT_BYTES -> Reason.TOO_LARGE
            else -> return null
        }
        return context.getString(reason.messageRes)
    }

    override fun send(
        peerID: String,
        recipientNickname: String,
        messageID: String,
        file: BitchatFilePacket
    ) = send(peerID, recipientNickname, messageID, file, null)

    override fun send(
        peerID: String,
        recipientNickname: String,
        messageID: String,
        file: BitchatFilePacket,
        walkieOptions: WalkieMediaSendOptions?
    ) {
        launchTrackedUpload(peerID, messageID) { upload ->
            var removed = false
            try {
                // Checked after putIfAbsent so a concurrent block cannot slip in between.
                if (!GroupIds.isGroup(peerID)) {
                    val currentRouter = router() ?: throw RemoteMediaException(Reason.RECIPIENT_UNREACHABLE)
                    if (currentRouter.isPeerBlockedFailClosed(peerID)) {
                        if (uploads.remove(messageID, upload) && !uploads.containsKey(messageID)) {
                            markBlockedFailure(messageID)
                        }
                        return@launchTrackedUpload
                    }
                }
                val reference = upload(file, messageID, upload)
                // Taking the upload out of the map is what decides a race with cancel().
                if (!uploads.remove(messageID, upload)) {
                    return@launchTrackedUpload
                }
                removed = true
                upload.job.ensureActive()
                if (GroupIds.isGroup(peerID)) {
                    // The group reports the status itself: it knows whom the message reached.
                    val sent = groups.send(
                        peerID,
                        messageID,
                        reference.encode(),
                        walkieOptions?.walkiePtt
                    )
                    if (!sent) throw RemoteMediaException(Reason.RECIPIENT_UNREACHABLE)
                    return@launchTrackedUpload
                }
                when (
                    router()?.sendOverInternet(
                        reference.encode(), peerID, recipientNickname, messageID
                    )
                ) {
                    InternetSendResult.SENT ->
                        AppStateStore.updatePrivateMessageStatus(messageID, DeliveryStatus.Sent)
                    InternetSendResult.BLOCKED ->
                        markBlockedFailure(messageID)
                    InternetSendResult.UNREACHABLE, null ->
                        throw RemoteMediaException(Reason.RECIPIENT_UNREACHABLE)
                }
            } catch (error: RemoteMediaException) {
                onSendFailed(peerID, messageID, file, error.reason, walkieOptions, upload, removed)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Remote media send failed: ${error.javaClass.simpleName}")
                onSendFailed(peerID, messageID, file, Reason.SERVER_UNREACHABLE, walkieOptions, upload, removed)
            }
        }
    }

    private fun onSendFailed(
        peerID: String,
        messageID: String,
        file: BitchatFilePacket,
        reason: Reason,
        walkieOptions: WalkieMediaSendOptions?,
        upload: Upload,
        alreadyRemoved: Boolean
    ) {
        // Makes room first: showing the failure lets the user send the same message again.
        // If cancel or a block already removed this token, leave status and any retry alone.
        if (!alreadyRemoved && !uploads.remove(messageID, upload)) return
        val heardLiveOverMesh = walkieOptions?.streamedLiveOverMesh
            ?: (LiveVoiceManager.burstIDFromVoiceFileName(file.fileName) != null)
        when {
            !GroupIds.isGroup(peerID) -> reportSendFailure(peerID, messageID, reason)
            // Leaving a group deletes its conversation, and an explanation would bring it back.
            !groups.isMember(peerID) -> AppStateStore.updatePrivateMessageStatus(
                messageID, DeliveryStatus.Failed(context.getString(reason.messageRes))
            )
            // Off the grid nothing can be uploaded, but the members in range heard it live.
            heardLiveOverMesh ->
                AppStateStore.updatePrivateMessageStatus(messageID, DeliveryStatus.Sent)
            else -> reportSendFailure(peerID, messageID, reason)
        }
    }

    override fun cancel(messageID: String): Boolean {
        val upload = uploads.remove(messageID) ?: return false
        upload.job.cancel()
        return true
    }

    /** Cancels active direct-message uploads whose recipient matches any of [peerScopes]. */
    fun cancelUploadsForPeerScopes(peerScopes: Set<String>) {
        if (uploads.isEmpty() || peerScopes.isEmpty()) return
        val normalizedScopes = peerScopes.mapNotNullTo(HashSet(peerScopes.size)) {
            it.trim().lowercase().takeIf(String::isNotEmpty)
        }
        if (normalizedScopes.isEmpty()) return
        val cancelled = mutableListOf<Pair<String, Upload>>()
        for ((messageID, upload) in uploads.entries) {
            if (GroupIds.isGroup(upload.peerID)) continue
            if (upload.peerID.trim().lowercase() !in normalizedScopes) continue
            if (uploads.remove(messageID, upload)) {
                upload.job.cancel()
                cancelled += messageID to upload
            }
        }
        if (cancelled.isEmpty()) return
        scope.launch {
            for ((messageID, upload) in cancelled) {
                synchronized(upload) {
                    if (!uploads.containsKey(messageID)) {
                        markBlockedFailure(messageID)
                    }
                }
            }
        }
    }

    private fun markBlockedFailure(messageID: String) {
        AppStateStore.updatePrivateMessageStatus(
            messageID,
            DeliveryStatus.Failed(context.getString(Reason.RECIPIENT_UNREACHABLE.messageRes))
        )
    }

    private suspend fun upload(
        file: BitchatFilePacket,
        messageID: String,
        upload: Upload
    ): RemoteMediaReference {
        val sealed = RemoteMediaCipher.seal(file.content)
        var reportedPercent = 0
        val url = blossom.upload(sealed.blob, sealed.blobSha256) { sentBytes ->
            val percent = (sentBytes * 100 / sealed.blob.size).toInt() /
                PROGRESS_STEP_PERCENT * PROGRESS_STEP_PERCENT
            // Every update is stored, so report steps rather than each chunk. A retry on another
            // server starts again at zero, which would look like going backwards.
            synchronized(upload) {
                if (uploads[messageID] === upload && percent > reportedPercent) {
                    reportedPercent = percent
                    AppStateStore.updatePrivateMessageStatus(
                        messageID,
                        DeliveryStatus.PartiallyDelivered(percent, 100)
                    )
                }
            }
        }
        return sealed.referenceAt(url, file.mimeType, file.fileName.takeLast(MAX_SENT_NAME_LENGTH))
    }

    private fun reportSendFailure(peerID: String, messageID: String, reason: Reason) {
        val explanation = context.getString(reason.messageRes)
        AppStateStore.updatePrivateMessageStatus(messageID, DeliveryStatus.Failed(explanation))
        AppStateStore.addPrivateMessage(
            peerID = peerID,
            msg = BitchatMessage.appNotice(
                content = context.getString(R.string.remote_media_not_sent, explanation),
                isPrivate = true,
                senderPeerID = peerID
            ),
            forceRead = true
        )
    }

    // Receiving

    /**
     * Loads without being asked, but only for people the user favorited or verified. Contacting a
     * server shows it this device's address, which strangers must not be able to trigger. Failed
     * downloads are not repeated.
     */
    fun loadIfTrusted(message: BitchatMessage) {
        if (message.remoteMedia == null || message.id in _loads.value) return
        scope.launch {
            val sender = message.senderPeerID ?: return@launch
            val isTrusted = try {
                isTrustedSender(sender)
            } catch (error: Exception) {
                Log.w(TAG, "Could not check sender trust: ${error.javaClass.simpleName}")
                false
            }
            if (isTrusted) load(message)
        }
    }

    /**
     * Fetches and decrypts a group walkie-talkie audio clip for immediate playback.
     *
     * Allowed when [allowGroupMemberWithoutFavorite] is true (explicitly tuned to the group in
     * walkie-talkie) or when [isTrustedSender] approves the sender. Joins any in-flight download
     * for [message] or returns the already-saved local file without double-downloading. Only a file
     * of the same sender in [conversationID] counts.
     */
    fun loadForWalkie(
        message: BitchatMessage,
        conversationID: String,
        allowGroupMemberWithoutFavorite: Boolean,
        onReady: (File?) -> Unit
    ) {
        if (message.type != BitchatMessageType.Audio) {
            onReady(null)
            return
        }
        val reference = message.remoteMedia
        if (reference == null) {
            val existing = findLocalMediaFile(message, conversationID)
                ?: File(message.content).takeIf { it.isFile }
            onReady(existing)
            return
        }
        if (reference.messageType != BitchatMessageType.Audio) {
            onReady(null)
            return
        }
        scope.launch {
            var delivered = false
            try {
                findLocalMediaFile(message, conversationID)?.let { local ->
                    delivered = true
                    onReady(local)
                    return@launch
                }
                val isAllowed = allowGroupMemberWithoutFavorite || run {
                    val sender = message.senderPeerID ?: return@run false
                    try {
                        isTrustedSender(sender)
                    } catch (error: Exception) {
                        Log.w(TAG, "Could not check sender trust: ${error.javaClass.simpleName}")
                        false
                    }
                }
                if (!isAllowed) {
                    delivered = true
                    onReady(null)
                    return@launch
                }
                findLocalMediaFile(message, conversationID)?.let { local ->
                    delivered = true
                    onReady(local)
                    return@launch
                }
                val job = ensureDownloadJob(message, reference, conversationID)
                job.join()
                val file = findLocalMediaFile(message, conversationID)
                delivered = true
                onReady(file)
            } finally {
                if (!delivered) {
                    onReady(null)
                }
            }
        }
    }

    fun load(message: BitchatMessage) {
        val reference = message.remoteMedia ?: return
        ensureDownloadJob(message, reference, AppStateStore.conversationIdForPrivateMessage(message))
    }

    private fun ensureDownloadJob(
        message: BitchatMessage,
        reference: RemoteMediaReference,
        conversationID: String?
    ): Job {
        val messageID = message.id
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            _loads.update { it + (messageID to RemoteMediaLoad.Loading) }
            val failure = try {
                download(reference, message, conversationID)
                null
            } catch (error: RemoteMediaException) {
                error.reason
            } catch (error: CancellationException) {
                _loads.update { it - messageID }
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Remote media download failed: ${error.javaClass.simpleName}")
                Reason.STORAGE
            }
            _loads.update {
                if (failure == null) it - messageID
                else it + (messageID to RemoteMediaLoad.Failed(failure.messageRes))
            }
        }
        val existing = downloads.putIfAbsent(messageID, job)
        if (existing != null) {
            job.cancel()
            return existing
        }
        job.invokeOnCompletion { downloads.remove(messageID, job) }
        job.start()
        return job
    }

    /** The saved file of [message]. An ID alone does not say which: other chats may reuse it. */
    private fun findLocalMediaFile(message: BitchatMessage, conversationID: String): File? {
        val canonicalID = ContactDirectory.canonicalConversationId(conversationID)
        val stored = AppStateStore.privateMessages.value.asSequence()
            .filter { (key, _) ->
                ContactDirectory.canonicalConversationId(key).equals(canonicalID, ignoreCase = true)
            }
            .flatMap { (_, messages) -> messages }
            .firstOrNull { it.id == message.id && it.senderPeerID == message.senderPeerID }
            ?: return null
        if (stored.remoteMedia != null) return null
        return File(stored.content).takeIf { it.isFile }
    }

    private suspend fun download(
        reference: RemoteMediaReference,
        message: BitchatMessage,
        conversationID: String?
    ) {
        // Same scope as sending: other files are not fetched, even from trusted contacts.
        if (reference.messageType == BitchatMessageType.File) {
            throw RemoteMediaException(Reason.UNSUPPORTED_TYPE)
        }
        val blob = blossom.download(
            url = reference.url,
            maxBytes = reference.sizeBytes + RemoteMediaCipher.OVERHEAD_BYTES
        )
        val content = RemoteMediaCipher.open(blob, reference)
        if (reference.messageType == BitchatMessageType.Image) requireSafeImage(content)

        // A saved file must end up either owned by its message or deleted, even during a panic wipe.
        withContext(NonCancellable) {
            val path = try {
                FileUtils.saveIncomingFile(
                    context,
                    BitchatFilePacket(
                        fileName = reference.localFileName,
                        fileSize = content.size.toLong(),
                        mimeType = reference.mimeType,
                        content = content
                    )
                )
            } catch (error: Exception) {
                throw RemoteMediaException(Reason.STORAGE, error)
            }
            if (!AppStateStore.replacePrivateMessageContent(message, path, conversationID)) {
                FileUtils.deleteStoredMediaPaths(context, listOf(path))
                throw RemoteMediaException(Reason.STORAGE)
            }
        }
    }

    /** A small file can still decode to a bitmap that exhausts memory, so check before showing it. */
    private fun requireSafeImage(content: ByteArray) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(content, 0, content.size, bounds)
        if (bounds.outWidth !in 1..MAX_IMAGE_SIDE_PIXELS ||
            bounds.outHeight !in 1..MAX_IMAGE_SIDE_PIXELS
        ) {
            throw RemoteMediaException(Reason.FAILED_SAFETY_CHECK)
        }
    }

    // Lifecycle

    /** Stops all work and waits until none can still write a file or send a message. */
    suspend fun cancelAll() {
        uploads.clear()
        downloads.clear()
        scope.coroutineContext.job.cancelChildren()
        scope.coroutineContext.job.children.toList().joinAll()
        _loads.value = emptyMap()
    }

    /** Runs [block] as the only upload for [messageID] in [uploads]. */
    private fun launchTrackedUpload(
        peerID: String,
        messageID: String,
        block: suspend (Upload) -> Unit
    ) {
        lateinit var upload: Upload
        val job = scope.launch(start = CoroutineStart.LAZY) { block(upload) }
        upload = Upload(peerID, job)
        if (uploads.putIfAbsent(messageID, upload) != null) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { uploads.remove(messageID, upload) }
        job.start()
    }

    companion object {
        private const val TAG = "RemoteMediaService"
        private const val PROGRESS_STEP_PERCENT = 5
        private const val MAX_IMAGE_SIDE_PIXELS = 4096
        private const val MAX_SENT_NAME_LENGTH = 100

        // Holds only the application context, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        internal var instance: RemoteMediaService? = null

        fun tryGetInstance(): RemoteMediaService? = instance

        fun getInstance(context: Context): RemoteMediaService =
            instance ?: synchronized(this) {
                instance ?: context.applicationContext.let { appContext ->
                    RemoteMediaService(
                        context = appContext,
                        blossom = BlossomClient(),
                        router = MessageRouter::tryGetInstance,
                        isTrustedSender = { isFavoriteOrVerified(appContext, it) },
                        scope = CoroutineScope(
                            SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
                                Log.e(TAG, "Remote media task failed: ${error.javaClass.simpleName}")
                            }
                        ),
                        groups = object : GroupMediaRoute {
                            private val runtime get() = GroupRuntime.getInstance(appContext)

                            override fun isMember(conversationID: String) =
                                runtime.isMember(conversationID)

                            override suspend fun send(
                                conversationID: String,
                                messageID: String,
                                content: String,
                                walkiePtt: WalkiePttPayload?
                            ) = runtime.sendPrepared(messageID, content, conversationID, walkiePtt)
                        }
                    )
                }.also { instance = it }
            }

        /** Geohash DMs use throwaway identities that never resolve to a contact, so they fail this. */
        private fun isFavoriteOrVerified(context: Context, peerID: String): Boolean {
            val contact = ContactDirectory.resolve(peerID)
            val fingerprint = contact.noisePublicKey?.let(ContactIdentityResolver::fingerprintHex)
                ?: ContactIdentityResolver
                    .fingerprintFromContactConversationId(contact.conversationID)
                ?: return false
            val isFavorite = contact.noisePublicKey?.let {
                FavoritesPersistenceService.shared.getFavoriteStatus(it)?.isFavorite
            } == true
            return isFavorite ||
                ContactDirectory.identityManagerProvider(context).isVerifiedFingerprint(fingerprint)
        }
    }
}
