package com.bitchat.android.chat.media

import android.util.Log
import com.bitchat.android.R
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.util.AppConstants
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Reads a file and sends it to a contact, a group, a channel or `#mesh`. */
internal class MediaFileSender(
    private val privateMedia: PrivateMediaRouter,
    private val publicMedia: PublicMediaSender,
    private val messages: MediaChatMessages,
    private val getString: (Int) -> String,
    private val mediaWorkDispatcher: CoroutineDispatcher
) {
    private companion object {
        const val TAG = "MediaFileSender"
        const val MAX_FILE_SIZE = AppConstants.Media.MAX_FILE_SIZE_BYTES
    }

    suspend fun readAndSend(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        filePath: String,
        nameAndMimeType: (File) -> Pair<String, String>,
        walkieOptions: WalkieMediaSendOptions? = null,
        /** The failed public message this one takes the place of. */
        replacedMessageID: String? = null
    ) {
        try {
            val filePacket = withContext(mediaWorkDispatcher) {
                val file = File(filePath)
                if (!file.exists()) {
                    Log.e(TAG, "Media file does not exist")
                    messages.addNotice(
                        toPeerIDOrNull, channelOrNull, getString(R.string.media_not_sent), replacedMessageID
                    )
                    return@withContext null
                }
                if (rejectIfOversized(file, toPeerIDOrNull, channelOrNull, replacedMessageID)) {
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
                privateMedia.sendPrivateFile(toPeerIDOrNull, filePacket, filePath, messageType, walkieOptions)
            } else {
                publicMedia.sendPublicFile(channelOrNull, filePacket, filePath, messageType, replacedMessageID)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Media send failed: ${e.message}", e)
            messages.addNotice(
                toPeerIDOrNull, channelOrNull, getString(R.string.media_not_sent), replacedMessageID
            )
        }
    }

    /**
     * Enforce the send-size cap with a user-visible failure posted to the
     * conversation the user is sending from. Returns true if the file is
     * oversized and the send was aborted.
     */
    private fun rejectIfOversized(
        file: File,
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        requiredMessageID: String?
    ): Boolean {
        val size = file.length()
        if (size <= MAX_FILE_SIZE) return false
        Log.e(TAG, "❌ File too large: $size bytes (max: $MAX_FILE_SIZE)")
        val sizeMb = size / (1024 * 1024)
        val maxMb = MAX_FILE_SIZE / (1024 * 1024)
        val text = getString(R.string.file_too_large_to_send).format(file.name, sizeMb, maxMb)
        messages.addNotice(toPeerIDOrNull, channelOrNull, text, requiredMessageID)
        return true
    }
}
