package com.bitchat.android.panic

/**
 * Explicit allow-list of non-sensitive device settings, onboarding flags, and runtime assets
 * preserved across a fail-closed panic wipe.
 *
 * Anything NOT explicitly listed here (identity keys, conversations, private groups, drafts,
 * favorites, geohash bookmarks, emoji history, remote media caches, attachments, AndroidKeyStore
 * aliases) is deleted unconditionally by [SandboxWipe].
 *
 * The one exception to "non-sensitive" is the Cashu wallet: a panic keeps the ecash, which is
 * money that exists nowhere else. The wallet removes the traces of its use before the wipe.
 */
object KeepList {

    /** Seals the Cashu wallet's seeds, which are kept with the wallet. */
    const val CASHU_SEED_KEY_ALIAS = "bitchat_cashu_seed"

    /** AndroidKeyStore aliases preserved across wipe. */
    val keptKeystoreAliases: Set<String> = setOf(CASHU_SEED_KEY_ALIAS)

    /**
     * Non-sensitive SharedPreferences base names (without `.xml`).
     * Never add identity, message, group, geohash, favorite, or emoji-history preferences here.
     */
    val keptPreferenceFiles: Set<String> = setOf(
        "bitchat_settings",
        "bitchat_permissions",
        "bitchat_debug_settings",
        "bitchat_mesh_service_prefs",
        "pow_preferences",
        "spam_filter_preferences",
        "relay_directory_prefs",
        "apk_release_metadata",
        "apk_network_cooldowns",
        "hotspot",
        // The Cashu wallet's mints, cut down to the ones that hold ecash before the wipe.
        "cashu_wallet",
        "androidx.work.util.id",
        "androidx.work.util.preferences"
    )

    /** SQLite database name prefixes preserved across wipe (non-sensitive WorkManager metadata). */
    val keptDatabasePrefixes: Set<String> = setOf(
        "androidx.work.workdb"
    )

    /** Relative paths under `dataDir` preserved intact (directories or files). */
    val keptRelativePaths: Set<String> = setOf(
        "files/arti/cache",
        "files/nostr_relays_latest.csv",
        "files/profileInstalled",
        "cache/universal_apk",
        // The Cashu wallet: ecash and its seeds, scrubbed of history before the wipe.
        "no_backup/cashu",
        "files/${PanicMarker.PENDING_FILE_NAME}",
        "files/${PanicMarker.STALE_SCREENS_FILE_NAME}",
        "files/${PanicOutcome.OUTCOME_FILE_NAME}",
        "code_cache",
        "oat",
        "app_dex",
        "lib"
    )

    /** Public relay CSV download prefixes under `cache/`. */
    val keptCachePrefixes: Set<String> = setOf(
        "relays_"
    )

    fun isKeptPreferenceFile(fileName: String): Boolean {
        val base = fileName.removeSuffix(".xml.bak").removeSuffix(".xml")
        return base in keptPreferenceFiles
    }

    fun isKeptDatabaseFile(fileName: String): Boolean =
        keptDatabasePrefixes.any { prefix -> fileName == prefix || fileName.startsWith("$prefix-") }

    fun isKeptRelativePath(relativePath: String): Boolean {
        val normalized = relativePath.trimStart('/').trimEnd('/')
        if (normalized in keptRelativePaths) return true
        if (keptRelativePaths.any { kept -> normalized.startsWith("$kept/") }) return true
        if (normalized.startsWith("no_backup/")) {
            val child = normalized.removePrefix("no_backup/")
            if (isKeptDatabaseFile(child)) return true
        }
        if (normalized.startsWith("cache/")) {
            val child = normalized.removePrefix("cache/")
            if (keptCachePrefixes.any { child.startsWith(it) }) return true
        }
        return false
    }

    /** True when [relativePath] is a parent container of at least one kept path. */
    fun isAncestorOfKeptPath(relativePath: String): Boolean {
        val normalized = relativePath.trimStart('/').trimEnd('/')
        if (normalized == "shared_prefs" || normalized == "databases" ||
            normalized == "no_backup" || normalized == "files" || normalized == "cache"
        ) {
            return true
        }
        return keptRelativePaths.any { kept -> kept.startsWith("$normalized/") }
    }
}
