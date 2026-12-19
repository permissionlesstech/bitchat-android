package com.bitchat.android.panic

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * How the last panic ended, kept for the first chat session after it to say. A panic ends its
 * process, so only the next one can tell the person whether the wipe confirmed.
 *
 * A file in `no_backup` holding one byte: confirmed or not. It names nothing of the wiped
 * identity, and [SandboxWipe] keeps it. It stays until [take] reads it, so a process that starts
 * in the background and dies before anyone opens the app does not lose the answer.
 */
class PanicOutcome(private val file: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, NAME))

    /**
     * Says that part of the panic did not confirm and no later process can make up for it. From
     * then on the outcome stays unconfirmed, whatever the startup wipe finds.
     */
    fun markUnconfirmed() = write(UNCONFIRMED)

    /**
     * Records the outcome once the startup wipe has confirmed. [confirmed] is lowered to
     * unconfirmed when [markUnconfirmed] was called before.
     */
    fun record(confirmed: Boolean) = write(if (confirmed && read() != UNCONFIRMED) CONFIRMED else UNCONFIRMED)

    /**
     * The outcome nobody has been told yet, and forgets it: true for a wipe that confirmed, false
     * for one that did not, null when there is nothing to say. An unreadable file is not a
     * confirmation.
     */
    fun take(): Boolean? {
        if (!file.exists()) return null
        val confirmed = read() == CONFIRMED
        file.delete()
        return confirmed
    }

    private fun read(): Int? = try {
        if (file.exists()) file.inputStream().use { it.read() } else null
    } catch (_: Exception) {
        UNCONFIRMED
    }

    private fun write(value: Int) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use {
            it.write(value)
            it.fd.sync()
        }
    }

    companion object {
        const val NAME = "panic_outcome"
        private const val UNCONFIRMED = 0
        private const val CONFIRMED = 1
    }
}
