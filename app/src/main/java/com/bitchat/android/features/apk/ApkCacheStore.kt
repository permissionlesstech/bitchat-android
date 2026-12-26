package com.bitchat.android.features.apk

import android.content.Context
import android.util.Log
import com.bitchat.android.features.apk.UniversalApkManager.ApkInfo
import com.bitchat.android.features.apk.UniversalApkManager.ApkSource
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The directory of everything about the shareable APK: the APK, its metadata, a partial download. */
internal fun apkCacheDir(context: Context): File =
    File(context.cacheDir, "universal_apk").also { it.mkdirs() }

/** For copying the APK: 128KB at a time. */
internal const val APK_BUFFER_SIZE = 128 * 1024

/** Keeps the one APK that is ready to be shared, and what is known about it. */
internal class ApkCacheStore(private val context: Context) {
    private companion object {
        const val TAG = "UniversalApk"
        const val METADATA_FILE_NAME = "universal_apk_info.json"
        const val APK_FILE_PREFIX = "bitchat-universal-"
    }

    private val cacheDir: File get() = apkCacheDir(context)
    private val metadataFile: File get() = File(cacheDir, METADATA_FILE_NAME)

    /**
     * Get information about the cached sharing APK, if it exists.
     */
    fun read(): ApkInfo? {
        return try {
            if (!metadataFile.exists()) {
                return null
            }

            val json = JSONObject(metadataFile.readText())
            val version = json.optString("version", "")
            val downloadDate = json.optLong("downloadDate", 0L)
            val size = json.optLong("size", 0L)
            val fileName = json.optString("fileName", "")
            val source = when (json.optString("source")) {
                ApkSource.INSTALLED.name -> ApkSource.INSTALLED
                // Migrate metadata written before downloads became mirror-agnostic.
                else -> ApkSource.DOWNLOADED
            }
            val downloadSourceId = json.optString("downloadSourceId")
                .takeIf { it.isNotBlank() }

            if (version.isBlank() || fileName.isBlank()) {
                return null
            }

            val apkFile = File(cacheDir, fileName)
            if (!apkFile.exists()) {
                Log.w(TAG, "Metadata exists but APK file not found: ${apkFile.path}")
                return null
            }
            val variant = runCatching {
                ShareableApkVariant.valueOf(json.optString("variant"))
            }.getOrNull() ?: DistributionInfoProvider.shareableApkVariant(apkFile)
            if (variant == null) {
                Log.w(TAG, "Cached APK is not a supported sharing variant")
                return null
            }

            ApkInfo(
                version = version,
                downloadDate = downloadDate,
                size = size,
                file = apkFile,
                source = source,
                variant = variant,
                downloadSourceId = downloadSourceId
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error reading cached APK info", e)
            null
        }
    }

    /**
     * Check if there's enough disk space to download the APK.
     * Requires 1.5x the file size for safety margin (temp + final file).
     * @throws ApkDownloadException if insufficient space
     */
    fun checkDiskSpace(requiredSize: Long) {
        val availableSpace = cacheDir.usableSpace
        val requiredWithMargin = (requiredSize * 1.5).toLong()

        if (availableSpace < requiredWithMargin) {
            val requiredMB = requiredWithMargin / 1024 / 1024
            val availableMB = availableSpace / 1024 / 1024
            val error = "Insufficient storage: need ${requiredMB}MB, have ${availableMB}MB"
            Log.e(TAG, error)
            throw ApkDownloadException(
                message = error,
                reason = ApkDownloadFailureReason.InsufficientStorage,
                messageArgs = listOf(requiredMB.toString(), availableMB.toString()),
                retryable = false
            )
        }
    }

    /** Where the APK of [version] is kept. [variantSuffix] tells apart what is not universal. */
    fun fileFor(version: String, variantSuffix: String = ""): File {
        val safeVersion = version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(cacheDir, "$APK_FILE_PREFIX$safeVersion$variantSuffix.apk")
    }

    /**
     * Commit [source] to [target] without removing a valid target first.
     * Both files live in the same cache directory, so this is a rename, not a
     * copy — no extra disk space is needed and ATOMIC_MOVE either fully
     * succeeds or leaves both files intact.
     */
    fun replaceFileSafely(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    /**
     * Save metadata about the downloaded APK.
     */
    fun saveMetadata(
        version: String,
        size: Long,
        fileName: String,
        source: ApkSource,
        variant: ShareableApkVariant,
        downloadSourceId: String?
    ) {
        val json = JSONObject().apply {
            put("version", version)
            put("downloadDate", System.currentTimeMillis())
            put("size", size)
            put("fileName", fileName)
            put("source", source.name)
            put("variant", variant.name)
            downloadSourceId?.let { put("downloadSourceId", it) }
        }

        val pendingMetadata = File(cacheDir, "$METADATA_FILE_NAME.new")
        pendingMetadata.writeText(json.toString())
        replaceFileSafely(pendingMetadata, metadataFile)
        Log.d(TAG, "Saved metadata: $version")
    }

    /**
     * Clean up old APK files (keep only the current one).
     */
    fun cleanupOldApks(except: File) {
        try {
            cacheDir.listFiles()?.forEach { file ->
                if (file != except &&
                    file.name.startsWith(APK_FILE_PREFIX) &&
                    file.name.endsWith(".apk")
                ) {
                    file.delete()
                    Log.d(TAG, "Cleaned up old APK: ${file.name}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error cleaning up old APKs", e)
        }
    }

    fun delete(info: ApkInfo) {
        info.file.delete()
        metadataFile.delete()
    }
}
