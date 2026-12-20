package com.bitchat.android.panic

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * A file in `no_backup` that says a panic wipe started and has not been confirmed. It survives
 * the process, so the next start can finish the wipe. [SandboxWipe] keeps it.
 *
 * An instance that was asked to [set] the marker reads as pending from then on, even when the
 * file could not be written: the process a panic started in never takes the marker for clear.
 */
class PanicMarker(private val file: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, NAME))

    @Volatile
    private var raised = false

    val pending: Boolean get() = raised || file.exists()

    /**
     * Writes the marker and forces it, and its directory entry, to disk before returning: without
     * the directory a power loss can drop the new file even though its contents were synced.
     */
    fun set() {
        raised = true
        val dir = file.parentFile
        dir?.mkdirs()
        FileOutputStream(file).use {
            it.write(1)
            it.fd.sync()
        }
        dir?.let(::syncDirectory)
    }

    /** Deletes the marker; true only once it is gone. A delete that failed is not a clear. */
    fun clear(): Boolean {
        val gone = file.delete() || !file.exists()
        if (gone) raised = false
        return gone
    }

    private fun syncDirectory(dir: File) {
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    companion object {
        const val NAME = "panic_pending"
        const val SAVED_SCREENS_STALE = "saved_screens_stale"

        /**
         * Says the system may still hold an Activity's state saved before a panic's wipe. Written
         * by the panic and by the startup wipe, and taken by the next Activity created, which then
         * starts with no saved state. Durable, because the process may die before that.
         */
        fun savedScreensStale(context: Context) = PanicMarker(File(context.noBackupFilesDir, SAVED_SCREENS_STALE))
    }
}
