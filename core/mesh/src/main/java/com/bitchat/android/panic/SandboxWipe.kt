package com.bitchat.android.panic

import android.content.Context
import android.util.Log
import com.bitchat.android.identity.SecureIdentityStateManager
import java.io.File
import java.security.KeyStore

data class WipeResult(
    val confirmed: Boolean,
    val leftoverPaths: List<String> = emptyList(),
    val keystoreCleared: Boolean = true
)

/**
 * Fail-closed sandbox eraser: deletes everything inside the app sandbox not explicitly protected
 * by [KeepList], clears every `AndroidKeyStore` alias not on it, and drops shared
 * encrypted-preference caches so no stale handle survives.
 */
object SandboxWipe {
    private const val TAG = "SandboxWipe"

    fun wipe(
        context: Context,
        keepList: KeepList = KeepList,
        wipeKeystore: () -> Boolean = ::wipeAndroidKeyStore
    ): WipeResult {
        val appContext = context.applicationContext ?: context
        val leftovers = linkedSetOf<String>()

        // 1. Wipe non-kept SharedPreferences
        val sharedPrefsDir = File(appContext.applicationInfo.dataDir, "shared_prefs")
        if (sharedPrefsDir.isDirectory) {
            sharedPrefsDir.listFiles().orEmpty().forEach { file ->
                if (!keepList.isKeptPreferenceFile(file.name)) {
                    val base = file.name.removeSuffix(".xml")
                    runCatching {
                        appContext.getSharedPreferences(base, Context.MODE_PRIVATE)
                            .edit()
                            .clear()
                            .commit()
                    }
                    runCatching { appContext.deleteSharedPreferences(base) }
                    if (file.exists() && !file.delete()) {
                        leftovers.add("shared_prefs/${file.name}")
                    }
                }
            }
        }

        // 2. Wipe non-kept SQLite databases
        appContext.databaseList().orEmpty().forEach { dbName ->
            if (!keepList.isKeptDatabaseFile(dbName)) {
                runCatching { appContext.deleteDatabase(dbName) }
            }
        }
        val databasesDir = File(appContext.applicationInfo.dataDir, "databases")
        if (databasesDir.isDirectory) {
            databasesDir.listFiles().orEmpty().forEach { file ->
                if (!keepList.isKeptDatabaseFile(file.name)) {
                    if (!deleteRecursively(file)) {
                        leftovers.add("databases/${file.name}")
                    }
                }
            }
        }

        // 3. Wipe non-kept files/directories inside dataDir
        val dataDir = File(appContext.applicationInfo.dataDir)
        if (dataDir.isDirectory) {
            wipeDirectory(root = dataDir, dir = dataDir, keepList = keepList, leftovers = leftovers)
        }

        // 4. Wipe external files & external cache completely (nothing there is on KeepList)
        val extFiles = runCatching { appContext.getExternalFilesDir(null) }.getOrNull()
        extFiles?.listFiles().orEmpty().forEach { child ->
            if (!deleteRecursively(child)) {
                leftovers.add("ext_files/${child.name}")
            }
        }
        val extCache = runCatching { appContext.externalCacheDir }.getOrNull()
        extCache?.listFiles().orEmpty().forEach { child ->
            if (!deleteRecursively(child)) {
                leftovers.add("ext_cache/${child.name}")
            }
        }

        // 5. Drop shared EncryptedSharedPreferences handle before clearing Keystore
        SecureIdentityStateManager.dropSharedStorage()

        // 6. Wipe AndroidKeyStore aliases
        val keystoreCleared = runCatching { wipeKeystore() }.getOrElse { e ->
            Log.e(TAG, "AndroidKeyStore wipe failed: ${e.javaClass.simpleName}")
            false
        }

        // 7. Verification re-scan: catch any non-kept file recreated concurrently during teardown.
        verifyNoLeftovers(
            sharedPrefsDir = sharedPrefsDir,
            databasesDir = databasesDir,
            dataDir = dataDir,
            extFiles = extFiles,
            extCache = extCache,
            keepList = keepList,
            leftovers = leftovers
        )

        return WipeResult(
            confirmed = leftovers.isEmpty() && keystoreCleared,
            leftoverPaths = leftovers.toList(),
            keystoreCleared = keystoreCleared
        )
    }

    private fun wipeDirectory(
        root: File,
        dir: File,
        keepList: KeepList,
        leftovers: MutableCollection<String>
    ) {
        val children = dir.listFiles().orEmpty()
        for (child in children) {
            val relative = child.relativeTo(root).path.replace(File.separatorChar, '/')
            if (relative == "shared_prefs" || relative == "databases") {
                continue
            }
            if (keepList.isKeptRelativePath(relative)) {
                continue
            }
            if (child.isDirectory && keepList.isAncestorOfKeptPath(relative)) {
                wipeDirectory(root, child, keepList, leftovers)
                continue
            }
            if (!deleteRecursively(child)) {
                leftovers.add(relative)
            }
        }
    }

    private fun verifyNoLeftovers(
        sharedPrefsDir: File,
        databasesDir: File,
        dataDir: File,
        extFiles: File?,
        extCache: File?,
        keepList: KeepList,
        leftovers: MutableCollection<String>
    ) {
        if (sharedPrefsDir.isDirectory) {
            sharedPrefsDir.listFiles().orEmpty().forEach { file ->
                if (!keepList.isKeptPreferenceFile(file.name)) {
                    leftovers.add("shared_prefs/${file.name}")
                }
            }
        }
        if (databasesDir.isDirectory) {
            databasesDir.listFiles().orEmpty().forEach { file ->
                if (!keepList.isKeptDatabaseFile(file.name)) {
                    leftovers.add("databases/${file.name}")
                }
            }
        }
        if (dataDir.isDirectory) {
            scanDirectoryForLeftovers(root = dataDir, dir = dataDir, keepList = keepList, leftovers = leftovers)
        }
        extFiles?.listFiles().orEmpty().forEach { child ->
            leftovers.add("ext_files/${child.name}")
        }
        extCache?.listFiles().orEmpty().forEach { child ->
            leftovers.add("ext_cache/${child.name}")
        }
    }

    private fun scanDirectoryForLeftovers(
        root: File,
        dir: File,
        keepList: KeepList,
        leftovers: MutableCollection<String>
    ) {
        val children = dir.listFiles().orEmpty()
        for (child in children) {
            val relative = child.relativeTo(root).path.replace(File.separatorChar, '/')
            if (relative == "shared_prefs" || relative == "databases") {
                continue
            }
            if (keepList.isKeptRelativePath(relative)) {
                continue
            }
            if (child.isDirectory && keepList.isAncestorOfKeptPath(relative)) {
                scanDirectoryForLeftovers(root, child, keepList, leftovers)
                continue
            }
            leftovers.add(relative)
        }
    }

    private fun deleteRecursively(target: File): Boolean {
        if (!target.exists()) return true
        if (target.isDirectory) {
            target.listFiles().orEmpty().forEach { child ->
                deleteRecursively(child)
            }
        }
        return target.delete() || !target.exists()
    }

    internal fun wipeAndroidKeyStore(): Boolean {
        val keyStore = try {
            KeyStore.getInstance("AndroidKeyStore")
        } catch (_: Exception) {
            // Environments without AndroidKeyStore (e.g. JVM Robolectric) have no Keystore keys.
            return true
        }
        keyStore.load(null)
        val aliases = keyStore.aliases().toList() - KeepList.keptKeystoreAliases
        var allRemoved = true
        for (alias in aliases) {
            try {
                keyStore.deleteEntry(alias)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete keystore alias: ${e.javaClass.simpleName}")
                allRemoved = false
            }
        }
        return allRemoved && keyStore.aliases().toList().all { it in KeepList.keptKeystoreAliases }
    }
}
