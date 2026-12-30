package com.bitchat.android.panic

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * Durable filesystem markers coordinating panic wipes across process restarts or power-loss
 * interruptions.
 */
object PanicMarker {
    internal const val PENDING_FILE_NAME = "panic_pending"
    internal const val STALE_SCREENS_FILE_NAME = "saved_screens_stale"

    private fun pendingFile(context: Context): File = File(context.filesDir, PENDING_FILE_NAME)
    private fun staleScreensFile(context: Context): File = File(context.filesDir, STALE_SCREENS_FILE_NAME)

    fun markPending(context: Context): Boolean = runCatching {
        writeDurable(pendingFile(context), "1")
        true
    }.getOrDefault(false)

    fun isPending(context: Context): Boolean = pendingFile(context).exists()

    fun clearPending(context: Context): Boolean {
        val file = pendingFile(context)
        return !file.exists() || file.delete()
    }

    fun markSavedScreensStale(context: Context) {
        runCatching {
            writeDurable(staleScreensFile(context), "1")
        }
    }

    fun takeSavedScreensStale(context: Context): Boolean {
        val file = staleScreensFile(context)
        if (!file.exists()) return false
        file.delete()
        return true
    }

    internal fun writeDurable(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        val tmp = File(parent, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                FileOutputStream(target).use { out ->
                    out.write(bytes)
                    out.flush()
                    out.fd.sync()
                }
                tmp.delete()
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }
}
