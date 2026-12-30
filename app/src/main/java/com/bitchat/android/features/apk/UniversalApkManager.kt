package com.bitchat.android.features.apk

import android.content.Context
import android.util.Log
import com.bitchat.android.BuildConfig
import com.bitchat.android.net.ArtiTorManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Manages local and downloaded APK artifacts for offline sharing.
 */
class UniversalApkManager(
    private val context: Context,
    private val downloadSources: List<ApkDownloadSource> = DefaultApkDownloadSources.all
) {
    init {
        require(downloadSources.map { it.id }.distinct().size == downloadSources.size) {
            "APK download source ids must be unique"
        }
    }

    companion object {
        private const val TAG = "UniversalApk"
        private const val ROUTE_READY_TIMEOUT_MILLIS = 60_000L
    }

    private val cacheStore = ApkCacheStore(context)
    private val resumeStore = ApkResumeStore(context)
    private val signatureVerifier = ApkSignatureVerifier(context)
    private val downloader = ApkHttpDownloader(
        resumeStore = resumeStore,
        cacheStore = cacheStore,
        rateLimits = ApkRateLimitStore(context)
    )

    /**
     * Get information about the cached sharing APK, if it exists.
     */
    fun getCachedApkInfo(): ApkInfo? = cacheStore.read()

    /**
     * Get the cached APK file, if it exists.
     */
    fun getCachedApk(): File? {
        return getCachedApkInfo()?.file
    }

    /**
     * Check if a partial (resumable) download exists.
     * Returns the progress percentage (0-100) or null if no partial download.
     */
    fun getPartialDownloadProgress(): Int? = resumeStore.progressPercent()

    /**
     * Prepare or read the best local sharing artifact. This never performs a
     * network request, so opening the About sheet cannot consume API quota or
     * wait for Tor.
     */
    suspend fun prepareLocalApkInfo(): ApkInfo? = withContext(Dispatchers.IO) {
        cacheInstalledApkIfPreferred() ?: getCachedApkInfo()
    }

    /**
     * Download from the configured sources. Each source gets one attempt in this
     * worker run; WorkManager owns retry/backoff across runs.
     */
    suspend fun downloadUniversalApk(
        progressCallback: ((Int) -> Unit)? = null,
        phaseCallback: ((ApkDownloader.DownloadPhase) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        if (downloadSources.isEmpty()) {
            return@withContext Result.failure(
                ApkDownloadException(
                    message = "No APK download sources are configured.",
                    reason = ApkDownloadFailureReason.NoSources,
                    retryable = false
                )
            )
        }

        try {
            phaseCallback?.invoke(ApkDownloader.DownloadPhase.AwaitingNetworkRoute)
            if (!ArtiTorManager.getInstance().awaitSelectedRoute(ROUTE_READY_TIMEOUT_MILLIS)) {
                return@withContext Result.failure(
                    ApkDownloadException(
                        message = "Tor is still connecting.",
                        reason = ApkDownloadFailureReason.TorConnecting,
                        retryable = true
                    )
                )
            }

            val failures = mutableListOf<ApkDownloadException>()
            val sources = sourcesWithResumeFirst()
            for ((index, source) in sources.withIndex()) {
                phaseCallback?.invoke(ApkDownloader.DownloadPhase.SelectingSource)
                if (index > 0) resumeStore.clear()

                try {
                    Log.d(TAG, "Downloading universal APK from ${source.displayName}")
                    phaseCallback?.invoke(ApkDownloader.DownloadPhase.Transferring)
                    val tempFile = downloader.downloadFromSource(source, progressCallback)

                    phaseCallback?.invoke(ApkDownloader.DownloadPhase.VerifyingSignature)
                    validateDownloadedApk(tempFile, source)

                    // Everything from here to the metadata write is plain blocking code, so a
                    // cancellation arriving during the (slow) signature check would otherwise go
                    // unobserved and commit the APK anyway. The verified temp file survives for
                    // resume; only the promotion is abandoned.
                    ensureActive()

                    val version = downloadedVersionName(tempFile)
                    val finalFile = cacheStore.fileFor(version)
                    // Package parsing above is blocking. A cancellation arriving while it runs
                    // must not promote the verified temporary file into the shareable slot.
                    ensureActive()
                    cacheStore.replaceFileSafely(tempFile, finalFile)
                    resumeStore.forgetProgress()

                    cacheStore.saveMetadata(
                        version = version,
                        size = finalFile.length(),
                        fileName = finalFile.name,
                        source = ApkSource.DOWNLOADED,
                        variant = ShareableApkVariant.UNIVERSAL,
                        downloadSourceId = source.id
                    )
                    cacheStore.cleanupOldApks(except = finalFile)
                    Log.d(TAG, "Universal APK downloaded successfully from ${source.displayName}")
                    return@withContext Result.success(finalFile)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val failure = e.asDownloadException(source)
                    failures += failure
                    Log.w(TAG, "${source.displayName} download failed", failure)
                    if (index < sources.lastIndex) {
                        Log.i(TAG, "Trying the next configured APK source")
                    }
                }
            }

            Result.failure(combineSourceFailures(failures))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error downloading APK", e)
            Result.failure(e)
        }
    }

    private fun sourcesWithResumeFirst(): List<ApkDownloadSource> {
        val tempFile = resumeStore.tempFile
        val resume = resumeStore.load()
        if (!tempFile.exists() || resume == null) return downloadSources

        val resumedSource = downloadSources.firstOrNull { it.id == resume.sourceId }
        if (resumedSource == null) {
            resumeStore.clear()
            return downloadSources
        }
        return listOf(resumedSource) + downloadSources.filterNot { it.id == resumedSource.id }
    }

    private fun validateDownloadedApk(tempFile: File, source: ApkDownloadSource) {
        if (!signatureVerifier.verifyApkSignature(tempFile)) {
            resumeStore.clear()
            throw ApkDownloadException(
                message = "APK from ${source.id} is not signed by a trusted BitChat release key.",
                reason = ApkDownloadFailureReason.UntrustedKey,
                messageArgs = listOf(source.displayName),
                retryable = false,
                sourceId = source.id
            )
        }
        if (!DistributionInfoProvider.isUniversalApk(tempFile)) {
            resumeStore.clear()
            throw ApkDownloadException(
                message = "${source.id} returned an architecture-specific APK.",
                reason = ApkDownloadFailureReason.NotUniversal,
                messageArgs = listOf(source.displayName),
                retryable = false,
                sourceId = source.id
            )
        }
    }

    private fun downloadedVersionName(apkFile: File): String {
        val packageInfo = context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
            ?: invalidDownloadedApk(ApkDownloadFailureReason.ApkUnreadable, "unreadable APK")
        if (packageInfo.packageName != context.packageName) {
            invalidDownloadedApk(ApkDownloadFailureReason.NotBitchat, "wrong package")
        }
        return packageInfo.versionName
            ?.takeIf { it.isNotBlank() }
            ?: invalidDownloadedApk(ApkDownloadFailureReason.NoVersion, "no version name")
    }

    private fun invalidDownloadedApk(
        reason: ApkDownloadFailureReason,
        logReason: String
    ): Nothing {
        resumeStore.clear()
        throw ApkDownloadException(
            message = "Downloaded APK rejected: $logReason",
            reason = reason,
            retryable = false
        )
    }

    private fun Exception.asDownloadException(source: ApkDownloadSource): ApkDownloadException {
        if (this is ApkDownloadException) return this
        return ApkDownloadException(
            message = "${source.id} download failed" + (message?.let { ": $it" } ?: "."),
            reason = ApkDownloadFailureReason.SourceFailed,
            messageArgs = listOf(source.displayName),
            retryable = this is IOException,
            sourceId = source.id,
            cause = this
        )
    }

    private fun combineSourceFailures(
        failures: List<ApkDownloadException>
    ): ApkDownloadException {
        if (failures.size == 1) return failures.single()
        if (failures.isEmpty()) {
            return ApkDownloadException(
                message = "APK download failed with no recorded source failure.",
                reason = ApkDownloadFailureReason.Generic,
                retryable = false
            )
        }
        // The per-source detail stays in the log line. Concatenating each source's sentence would
        // mean re-assembling localized text here, where there is no Context to resolve it with.
        return ApkDownloadException(
            message = "All configured APK sources failed: " +
                failures.joinToString(" • ") { it.message ?: "Unknown error" },
            reason = ApkDownloadFailureReason.AllSourcesFailed,
            retryable = failures.any { it.retryable },
            cause = failures.last()
        )
    }

    /**
     * Cache the APK this process was installed from when it is a standalone
     * universal or ARM64 artifact. A base APK from a split install is incomplete.
     */
    private fun cacheInstalledApkIfPreferred(): ApkInfo? {
        return try {
            val applicationInfo = context.applicationInfo
            if (!applicationInfo.splitSourceDirs.isNullOrEmpty()) {
                return null
            }

            val installedApk = File(applicationInfo.sourceDir)
            if (!installedApk.isFile || installedApk.length() <= 0L) {
                return null
            }
            val installedVariant = DistributionInfoProvider.shareableApkVariant(installedApk)
            if (installedVariant == null) {
                Log.d(TAG, "Installed APK is not a supported sharing variant")
                return null
            }

            val installedVersion = installedVersionName()
            val cachedInfo = getCachedApkInfo()

            // Downloading the universal release is an explicit compatibility
            // choice. Keep it even when the running ARM64 build is newer; the
            // user can delete it from the UI to return to the local artifact.
            if (installedVariant == ShareableApkVariant.ARM64 &&
                cachedInfo?.source == ApkSource.DOWNLOADED &&
                cachedInfo.variant == ShareableApkVariant.UNIVERSAL
            ) {
                return cachedInfo
            }

            // Keep an already cached artifact if it is the same version or
            // newer. Otherwise prefer the running build so sharing cannot
            // silently downgrade recipients to an older downloadable release.
            if (cachedInfo != null &&
                !AppVersion.isNewer(cachedInfo.version, installedVersion)
            ) {
                return cachedInfo
            }

            cacheStore.checkDiskSpace(installedApk.length())
            val variantSuffix = when (installedVariant) {
                ShareableApkVariant.UNIVERSAL -> ""
                ShareableApkVariant.ARM64 -> "-arm64-v8a"
            }
            val finalFile = cacheStore.fileFor(installedVersion, variantSuffix)
            val pendingFile = File(finalFile.path + ".new")

            installedApk.inputStream().use { input ->
                FileOutputStream(pendingFile).use { output ->
                    input.copyTo(output, APK_BUFFER_SIZE)
                }
            }
            cacheStore.replaceFileSafely(pendingFile, finalFile)

            cacheStore.saveMetadata(
                version = installedVersion,
                size = finalFile.length(),
                fileName = finalFile.name,
                source = ApkSource.INSTALLED,
                variant = installedVariant,
                downloadSourceId = null
            )
            cacheStore.cleanupOldApks(except = finalFile)

            Log.d(TAG, "Cached running standalone APK for offline sharing")
            getCachedApkInfo()
        } catch (e: Exception) {
            Log.w(TAG, "Running APK cannot be used as a standalone sharing artifact", e)
            null
        }
    }

    private fun installedVersionName(): String {
        return context.packageManager
            .getPackageInfo(context.packageName, 0)
            .versionName
            ?.takeIf { it.isNotBlank() }
            ?: BuildConfig.VERSION_NAME
    }

    /**
     * Delete the cached universal APK.
     */
    fun deleteCachedApk(): Boolean {
        return try {
            val info = getCachedApkInfo()
            if (info != null) {
                cacheStore.delete(info)
                resumeStore.forgetProgress()
                Log.d(TAG, "Deleted cached APK: ${info.version}")
                true
            } else {
                Log.w(TAG, "No cached APK to delete")
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting cached APK", e)
            false
        }
    }

    /**
     * Information about a cached APK.
     */
    data class ApkInfo(
        val version: String,
        val downloadDate: Long,
        val size: Long,
        val file: File,
        val source: ApkSource,
        val variant: ShareableApkVariant,
        val downloadSourceId: String?
    )

    enum class ApkSource {
        INSTALLED,
        DOWNLOADED
    }
}
