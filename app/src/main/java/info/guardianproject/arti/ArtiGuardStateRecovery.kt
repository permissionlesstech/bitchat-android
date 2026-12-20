package info.guardianproject.arti

import java.io.File

/**
 * Arti refuses to start when `state/guards.json` is not valid JSON, then every
 * retry reads the same file. Moving that file aside lets the next init rebuild
 * guard state without touching the rest of the app's data.
 */
object ArtiGuardStateRecovery {
    private val GUARDS_FILE_REGEX = Regex("""(?:^|[\s/\\:"'])guards\.json(?:$|[\s:"'),;])""")

    fun isCorruptPersistentGuardState(logs: List<String>): Boolean {
        return logs.any { isCorruptPersistentGuardEntry(it) }
    }

    private fun isCorruptPersistentGuardEntry(entry: String): Boolean {
        val text = entry.lowercase()
        if (text.isBlank()) return false
        val mentionsGuardsFile = GUARDS_FILE_REGEX.containsMatchIn(text)
        val mentionsPersistentGuard =
            text.contains("persistent") || text.contains("guard manager")
        val jsonCorruption =
            text.contains("json error") || text.contains("corrupted data in persistent state")
        return mentionsGuardsFile && mentionsPersistentGuard && jsonCorruption
    }

    /**
     * Rename `guards.json` so Arti can create a fresh one. Other files in the
     * state directory stay put. Returns the quarantined file, or null when
     * there was nothing to move.
     */
    fun quarantineGuardsFile(dataDir: File, nowMillis: Long = System.currentTimeMillis()): File? {
        // The JNI bridge configures dataDir/state as the root. Arti's persistent-state
        // manager creates its own state directory within that root.
        val stateDir = dataDir.resolve("state").resolve("state")
        if (!stateDir.isDirectory) return null
        val guards = File(stateDir, "guards.json")
        if (!guards.isFile) return null
        val canonicalStateDir = runCatching { stateDir.canonicalFile }.getOrNull() ?: return null
        val canonicalGuards = runCatching { guards.canonicalFile }.getOrNull() ?: return null
        if (canonicalGuards.parentFile != canonicalStateDir || canonicalGuards.name != "guards.json") {
            return null
        }

        var dest = File(stateDir, "guards.json.corrupt-$nowMillis")
        var suffix = 0
        while (dest.exists()) {
            suffix++
            dest = File(stateDir, "guards.json.corrupt-$nowMillis-$suffix")
        }
        if (!guards.renameTo(dest)) {
            return try {
                guards.copyTo(dest, overwrite = false)
                if (!guards.delete()) {
                    dest.delete()
                    null
                } else {
                    dest
                }
            } catch (_: Exception) {
                dest.delete()
                null
            }
        }
        return dest
    }
}
