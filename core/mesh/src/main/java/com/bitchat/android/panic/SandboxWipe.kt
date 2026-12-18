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
 * by [KeepList], clears every `AndroidKeyStore` alias, and drops shared encrypted-preference
 * caches so no stale handle survives.
 */
object SandboxWipe {
    private const val TAG = "SandboxWipe"

    fun wipe(
        context: Context,
        keepList: KeepList = KeepList,
        wipeKeystore: () -> Boolean = ::wipeAndroidKeyStore
    ): WipeResult {
        val appContext = context.applicationContext ?: context
        val leftovers = mutableListOf<String>()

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
        runCatching { appContext.getExternalFilesDir(null) }.getOrNull()?.let { extFiles ->
            extFiles.listFiles().orEmpty().forEach { child ->
                if (!deleteRecursively(child)) {
                    leftovers.add("ext_files/${child.name}")
                }
            }
        }
        runCatching { appContext.externalCacheDir }.getOrNull()?.let { extCache ->
            extCache.listFiles().orEmpty().forEach { child ->
                if (!deleteRecursively(child)) {
                    leftovers.add("ext_cache/${child.name}")
                }
            }
        }

        // 5. Drop shared EncryptedSharedPreferences handle before clearing Keystore
        SecureIdentityStateManager.dropSharedStorage()

        // 6. Wipe AndroidKeyStore aliases
        val keystoreCleared = runCatching { wipeKeystore() }.getOrElse { e ->
            Log.e(TAG, "AndroidKeyStore wipe failed: ${e.javaClass.simpleName}")
            false
        }

        return WipeResult(
            confirmed = leftovers.isEmpty() && keystoreCleared,
            leftoverPaths = leftovers,
            keystoreCleared = keystoreCleared
        )
    }

    private fun wipeDirectory(
        root: File,
        dir: File,
        keepList: KeepList,
        leftovers: MutableList<String>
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
        val aliases = keyStore.aliases().toList()
        var allRemoved = true
        for (alias in aliases) {
            try {
                keyStore.deleteEntry(alias)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete keystore alias: ${e.javaClass.simpleName}")
                allRemoved = false
            }
        }
        return allRemoved && !keyStore.aliases().hasMoreElements()
    }
}
