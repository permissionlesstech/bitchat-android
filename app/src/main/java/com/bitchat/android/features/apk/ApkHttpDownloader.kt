package com.bitchat.android.features.apk

import android.util.Log
import com.bitchat.android.net.OkHttpProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException

/**
 * Downloads the APK of one source into the temporary file of [resumeStore], going on with what is
 * there if the server confirms that it is still the same file.
 */
internal class ApkHttpDownloader(
    private val resumeStore: ApkResumeStore,
    cacheStore: ApkCacheStore,
    private val rateLimits: ApkRateLimitStore
) {
    private companion object {
        const val TAG = "UniversalApk"
    }

    private val receiver = ApkResponseReceiver(resumeStore, cacheStore, rateLimits)

    suspend fun downloadFromSource(
        source: ApkDownloadSource,
        progressCallback: ((Int) -> Unit)?
    ): File {
        val tempFile = resumeStore.tempFile
        var resume = resumeStore.load()
        if (resume?.sourceId != source.id) {
            resumeStore.clear()
            resume = null
        }

        var existingBytes = if (resume != null && tempFile.exists()) tempFile.length() else 0L
        if (resume != null && resume.expectedSize > 0L && existingBytes == resume.expectedSize) {
            Log.d(TAG, "Partial file is complete; continuing with APK verification")
            return tempFile
        }
        if (resume != null && resume.expectedSize > 0L && existingBytes > resume.expectedSize) {
            resumeStore.clear()
            resume = null
            existingBytes = 0L
        }

        val resumeUrl = resume?.endpointUrl?.takeIf { it in source.latestApkUrls }
        if (resume != null && resumeUrl == null) {
            resumeStore.clear()
            resume = null
            existingBytes = 0L
        }

        val endpoints = listOfNotNull(resumeUrl) +
            source.latestApkUrls.filterNot { it == resumeUrl }
        var lastFailure: ApkDownloadException? = null
        for ((index, endpointUrl) in endpoints.withIndex()) {
            if (index > 0) {
                resumeStore.clear()
                resume = null
                existingBytes = 0L
            }

            // A Range request is only safe with a validator. Without If-Range, a
            // newly published release could be appended to bytes from the old one.
            if (existingBytes > 0L && resume?.validator == null) {
                resumeStore.clear()
                resume = null
                existingBytes = 0L
            }

            try {
                executeDownloadRequest(
                    source = source,
                    endpointUrl = endpointUrl,
                    tempFile = tempFile,
                    existingBytes = existingBytes,
                    resume = resume,
                    progressCallback = progressCallback
                )
                return tempFile
            } catch (e: ApkDownloadException) {
                lastFailure = e
                val assetNameFallback = shouldTryNextSourceUrl(
                    error = e,
                    hasMoreUrls = index < endpoints.lastIndex
                )
                if (!assetNameFallback) throw e
                Log.i(TAG, "APK filename not found; trying ${source.displayName}'s fallback URL")
            }
        }
        throw lastFailure
            ?: ApkDownloadException(
                message = "${source.id} has no usable APK URL.",
                reason = ApkDownloadFailureReason.NoUsableUrl,
                messageArgs = listOf(source.displayName),
                retryable = false
            )
    }

    private suspend fun executeDownloadRequest(
        source: ApkDownloadSource,
        endpointUrl: String,
        tempFile: File,
        existingBytes: Long,
        resume: ApkResumeInfo?,
        progressCallback: ((Int) -> Unit)?
    ) {
        val routedClient = downloadClient()
        val rateLimitScope = "apk_asset_${source.id}"
        val now = System.currentTimeMillis()
        rateLimits.retryAtMillis(rateLimitScope, routedClient.route, now)?.let { deadline ->
            throw rateLimits.blockedException(source, deadline)
        }

        val request = Request.Builder()
            // Always start from the configured source endpoint. If a release changed,
            // If-Range makes the server return 200 and we overwrite the partial.
            .url(endpointUrl)
            .addHeader("User-Agent", "BitChat-Android")
            .apply {
                if (existingBytes > 0L) {
                    addHeader("Range", "bytes=$existingBytes-")
                    resume?.validator?.let { addHeader("If-Range", it) }
                }
            }
            .build()

        downloadToTempFile(
            call = routedClient.client.newCall(request),
            transfer = ApkTransfer(
                source = source,
                rateLimitScope = rateLimitScope,
                route = routedClient.route,
                endpointUrl = endpointUrl,
                tempFile = tempFile,
                existingBytes = existingBytes,
                previousResume = resume,
                progressCallback = progressCallback
            )
        )
    }

    // Download client: inherits the current client's actual route but has no call timeout for
    // large files that can take minutes. Keep the route attached for route-specific cooldowns.
    private fun downloadClient(): OkHttpProvider.RoutedClient {
        val routed = OkHttpProvider.routedHttpClient()
        return routed.copy(
            client = routed.client.newBuilder()
                .callTimeout(0, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        )
    }

    /** Streams an HTTP response into the temporary file. Cancellation cancels the OkHttp call. */
    private suspend fun downloadToTempFile(
        call: Call,
        transfer: ApkTransfer
    ) = suspendCancellableCoroutine { continuation ->
        fun completeSuccessfully() {
            if (continuation.isActive) continuation.resumeWith(Result.success(Unit))
        }

        fun completeWithError(error: Throwable) {
            if (continuation.isActive) continuation.resumeWith(Result.failure(error))
        }

        continuation.invokeOnCancellation { call.cancel() }

        try {
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    completeWithError(unreachable(transfer.source, e))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            receiver.requireHttps(transfer, response)
                            if (response.code == 416) {
                                receiver.requireAlreadyComplete(transfer, response)
                                completeSuccessfully()
                                return
                            }
                            receiver.receive(transfer, response)
                        }
                        completeSuccessfully()
                    } catch (e: Exception) {
                        completeWithError(e)
                    }
                }
            })
        } catch (e: Exception) {
            completeWithError(e)
        }
    }

    private fun unreachable(source: ApkDownloadSource, cause: IOException) = ApkDownloadException(
        message = "${source.id} could not be reached" +
            (cause.message?.let { ": $it" } ?: "."),
        reason = ApkDownloadFailureReason.Unreachable,
        messageArgs = listOf(source.displayName),
        retryable = true,
        sourceId = source.id,
        cause = cause
    )
}
