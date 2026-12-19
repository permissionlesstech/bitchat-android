package com.bitchat.android.features.media.remote

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.annotation.StringRes
import com.bitchat.android.core.chat.R
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.identity.scope.IdentityScoped
import com.bitchat.android.identity.scope.IdentityTeardown
import com.bitchat.android.nostr.NostrHttpClients
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.media.remote.RemoteMediaException.Reason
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
import com.bitchat.android.services.MessageRouterHolder
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/** Progress of fetching one received file. A message without a state has not been asked for. */
sealed interface RemoteMediaLoad {
    data object Loading : RemoteMediaLoad
    data class Failed(@param:StringRes val messageRes: Int) : RemoteMediaLoad
}

/**
 * Photos and voice notes for contacts that are only reachable over the internet.
 *
 * Nostr relays do not carry files, so the sender encrypts the file, uploads it to a public server
 * and sends a [RemoteMediaReference] through the ordinary private-message path. The receiver
 * downloads and decrypts it, then replaces the reference in the message with the local file. From
 * then on the message is the same as one received over the mesh.
 *
 * Owned by the identity, so transfers outlive the activity and end with the identity whose
 * conversations they write to.
 */
@IdentityScoped
class RemoteMediaService internal constructor(
    private val context: Context,
    private val blossom: BlossomClient,
    private val router: () -> MessageRouter?,
    private val isTrustedSender: (peerID: String) -> Boolean,
    private val appStateStore: AppStateStore,
    private val scope: CoroutineScope
) : InternetMediaSender {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        httpClients: NostrHttpClients,
        // Peeked, never built: a transfer must not create a router, and with it a mesh.
        routerHolder: MessageRouterHolder,
        contactDirectory: ContactDirectory,
        favorites: Lazy<FavoritesPersistenceService>,
        appStateStore: AppStateStore,
        teardown: IdentityTeardown,
    ) : this(
        context = context,
        blossom = BlossomClient(httpClients),
        router = routerHolder::peek,
        isTrustedSender = { isFavoriteOrVerified(context, contactDirectory, favorites.get(), it) },
        appStateStore = appStateStore,
        scope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
                Log.e(TAG, "Remote media task failed: ${error.javaClass.simpleName}")
            }
        )
    ) {
        teardown.register("RemoteMediaService") { scope.cancel() }
    }

    private val uploads = ConcurrentHashMap<String, Job>()
    private val downloads = ConcurrentHashMap<String, Job>()

    private val _loads = MutableStateFlow<Map<String, RemoteMediaLoad>>(emptyMap())
    /** Downloads by message ID. */
    val loads: StateFlow<Map<String, RemoteMediaLoad>> = _loads.asStateFlow()

    // Sending

    override fun canReach(peerID: String): Boolean =
        runCatching { router()?.canReachOverInternet(peerID) }.getOrNull() == true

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
    ) {
        launchTracked(uploads, messageID) { job ->
            try {
                val reference = upload(file, messageID)
                // Taking the job out of the map is what decides a race with cancel().
                if (!uploads.remove(messageID, job)) return@launchTracked
                job.ensureActive()
                val sent = router()?.sendOverInternet(
                    reference.encode(), peerID, recipientNickname, messageID
                ) == true
                if (!sent) throw RemoteMediaException(Reason.RECIPIENT_UNREACHABLE)
                appStateStore.updatePrivateMessageStatus(messageID, DeliveryStatus.Sent)
            } catch (error: RemoteMediaException) {
                reportSendFailure(peerID, messageID, error.reason)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Remote media send failed: ${error.javaClass.simpleName}")
                reportSendFailure(peerID, messageID, Reason.SERVER_UNREACHABLE)
            }
        }
    }

    override fun cancel(messageID: String): Boolean {
        val job = uploads.remove(messageID) ?: return false
        job.cancel()
        return true
    }

    private suspend fun upload(file: BitchatFilePacket, messageID: String): RemoteMediaReference {
        val sealed = RemoteMediaCipher.seal(file.content)
        var reportedPercent = 0
        val url = blossom.upload(sealed.blob, sealed.blobSha256) { sentBytes ->
            val percent = (sentBytes * 100 / sealed.blob.size).toInt() /
                PROGRESS_STEP_PERCENT * PROGRESS_STEP_PERCENT
            // Every update is stored, so report steps rather than each chunk. A retry on another
            // server starts again at zero, which would look like going backwards.
            if (percent > reportedPercent && uploads.containsKey(messageID)) {
                reportedPercent = percent
                appStateStore.updatePrivateMessageStatus(
                    messageID,
                    DeliveryStatus.PartiallyDelivered(percent, 100)
                )
            }
        }
        return sealed.referenceAt(url, file.mimeType, file.fileName.takeLast(MAX_SENT_NAME_LENGTH))
    }

    private fun reportSendFailure(peerID: String, messageID: String, reason: Reason) {
        val explanation = context.getString(reason.messageRes)
        appStateStore.updatePrivateMessageStatus(messageID, DeliveryStatus.Failed(explanation))
        appStateStore.addPrivateMessage(
            peerID = peerID,
            msg = BitchatMessage(
                sender = "system",
                content = context.getString(R.string.remote_media_not_sent, explanation),
                timestamp = Date(),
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

    fun load(message: BitchatMessage) {
        val reference = message.remoteMedia ?: return
        launchTracked(downloads, message.id) {
            _loads.update { it + (message.id to RemoteMediaLoad.Loading) }
            val failure = try {
                download(reference, message.id)
                null
            } catch (error: RemoteMediaException) {
                error.reason
            } catch (error: CancellationException) {
                _loads.update { it - message.id }
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Remote media download failed: ${error.javaClass.simpleName}")
                Reason.STORAGE
            }
            _loads.update {
                if (failure == null) it - message.id
                else it + (message.id to RemoteMediaLoad.Failed(failure.messageRes))
            }
        }
    }

    private suspend fun download(reference: RemoteMediaReference, messageID: String) {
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
            if (!appStateStore.replacePrivateMessageContent(messageID, path)) {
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

    /** Runs [block] as the only transfer for [messageID] in [jobs]. */
    private fun launchTracked(
        jobs: ConcurrentHashMap<String, Job>,
        messageID: String,
        block: suspend (Job) -> Unit
    ) {
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) { block(job) }
        if (jobs.putIfAbsent(messageID, job) != null) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { jobs.remove(messageID, job) }
        job.start()
    }

    private companion object {
        const val TAG = "RemoteMediaService"
        const val PROGRESS_STEP_PERCENT = 5
        const val MAX_IMAGE_SIDE_PIXELS = 4096
        const val MAX_SENT_NAME_LENGTH = 100

        /** Geohash DMs use throwaway identities that never resolve to a contact, so they fail this. */
        private fun isFavoriteOrVerified(
            context: Context,
            contactDirectory: ContactDirectory,
            favorites: FavoritesPersistenceService,
            peerID: String
        ): Boolean {
            val contact = contactDirectory.resolve(peerID)
            val fingerprint = contact.noisePublicKey?.let(ContactIdentityResolver::fingerprintHex)
                ?: ContactIdentityResolver
                    .fingerprintFromContactConversationId(contact.conversationID)
                ?: return false
            val isFavorite = contact.noisePublicKey?.let {
                favorites.getFavoriteStatus(it)?.isFavorite
            } == true
            return isFavorite ||
                SecureIdentityStateManager(context).isVerifiedFingerprint(fingerprint)
        }
    }
}
