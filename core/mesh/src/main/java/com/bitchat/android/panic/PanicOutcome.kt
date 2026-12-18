package com.bitchat.android.panic

import android.content.Context
import java.io.File

/**
 * Persists the verified outcome of the most recent panic wipe across the process restart so the
 * fresh chat session announces `"all data wiped"` only when every stage confirmed, or
 * `"wipe incomplete"` if any stage failed.
 */
enum class PanicOutcome(internal val wireValue: String) {
    COMPLETE("complete"),
    INCOMPLETE("incomplete");

    companion object {
        internal const val OUTCOME_FILE_NAME = "panic_outcome"

        private fun outcomeFile(context: Context): File =
            File(context.filesDir, OUTCOME_FILE_NAME)

        fun record(context: Context, outcome: PanicOutcome) {
            runCatching {
                context.filesDir.mkdirs()
                outcomeFile(context).writeText(outcome.wireValue)
            }
        }

        fun consume(context: Context): PanicOutcome? {
            val file = outcomeFile(context)
            if (!file.exists()) return null
            val raw = runCatching { file.readText().trim() }.getOrNull()
            file.delete()
            return entries.firstOrNull { it.wireValue == raw } ?: INCOMPLETE
        }
    }
}
