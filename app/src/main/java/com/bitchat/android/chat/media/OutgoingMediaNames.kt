package com.bitchat.android.chat.media

import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.OutgoingMediaFileName
import java.io.File

/** The file name and MIME type each kind of media is sent under. */
internal object OutgoingMediaNames {
    private val PICKED_FILE_PREFIX = Regex("^send_\\d+_(?=.)")

    fun voiceNoteNameAndType(file: File) =
        LiveVoiceManager.outgoingVoiceNoteName(file.name) to "audio/mp4"

    @Suppress("UNUSED_PARAMETER")
    fun imageNameAndType(file: File) = OutgoingMediaFileName.image() to "image/jpeg"

    // A live stream's final keeps the name that ties it to the stream its viewers already have.
    fun videoNameAndType(file: File) = file.name to "video/mp4"

    // The file picker stores its copy as send_<timestamp>_<original name>.
    fun fileNameAndType(file: File) =
        file.name.replace(PICKED_FILE_PREFIX, "") to FileUtils.getMimeTypeFromExtension(file.name)

    fun nameAndTypeFor(type: BitchatMessageType): (File) -> Pair<String, String> =
        when (type) {
            BitchatMessageType.Image -> ::imageNameAndType
            BitchatMessageType.Audio -> ::voiceNoteNameAndType
            BitchatMessageType.Video -> ::videoNameAndType
            else -> ::fileNameAndType
        }
}
