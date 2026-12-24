package com.bitchat.android.util

import android.util.Log
import com.bitchat.android.net.OkHttpProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Downloads the APK of one source into the temporary file of [resumeStore], going on with what is
 * there if the server confirms that it is still the same file.
 */
internal class ApkHttpDownloader(
    private val resumeStore: ApkResumeStore,
    private val cacheStore: ApkCacheStore,
    private val rateLimits: ApkRateLimitStore
) {
    private companion object {
        const val TAG = "UniversalApk"
    }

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
            source = source,
            rateLimitScope = rateLimitScope,
            route = routedClient.route,
            endpointUrl = endpointUrl,
            tempFile = tempFile,
            existingBytes = existingBytes,
            previousResume = resume,
            progressCallback = progressCallback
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

    /**
     * Streams an HTTP response into [tempFile]. Cancellation cancels the OkHttp
     * call, and resume metadata is committed before bytes are appended.
     */
    private suspend fun downloadToTempFile(
        call: Call,
        source: ApkDownloadSource,
        rateLimitScope: String,
        route: OkHttpProvider.Route,
        endpointUrl: String,
        tempFile: File,
        existingBytes: Long,
        previousResume: ApkResumeInfo?,
        progressCallback: ((Int) -> Unit)?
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
                    completeWithError(
                        ApkDownloadException(
                            message = "${source.id} could not be reached" +
                                (e.message?.let { ": $it" } ?: "."),
                            reason = ApkDownloadFailureReason.Unreachable,
                            messageArgs = listOf(source.displayName),
                            retryable = true,
                            sourceId = source.id,
                            cause = e
                        )
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!response.request.url.isHttps) {
                                throw ApkDownloadException(
                                    message = "${source.id} redirected to an insecure URL.",
                                    reason = ApkDownloadFailureReason.InsecureRedirect,
                                    messageArgs = listOf(source.displayName),
                                    retryable = false,
                                    sourceId = source.id
                                )
                            }
                            if (response.code == 416) {
                                val total = parseUnsatisfiedContentRangeTotal(
                                    response.header("Content-Range")
                                )
                                if (total != null && total == existingBytes && tempFile.length() == total) {
                                    completeSuccessfully()
                                    return
                                }
                                resumeStore.clear()
                                throw ApkDownloadException(
                                    message = "${source.id} rejected the saved download position.",
                                    reason = ApkDownloadFailureReason.ResumeRejected,
                                    messageArgs = listOf(source.displayName),
                                    retryable = true,
                                    sourceId = source.id,
                                    httpCode = response.code
                                )
                            }
                            if (!response.isSuccessful) {
                                val failure = ApkDownloadHttpErrors.fromResponse(
                                    source = source,
                                    code = response.code,
                                    responseMessage = response.message,
                                    retryAfter = response.header("Retry-After"),
                                    rateLimitRemaining = response.header("X-RateLimit-Remaining"),
                                    rateLimitResetEpochSeconds =
                                        response.header("X-RateLimit-Reset")
                                )
                                if (failure.reason == ApkDownloadFailureReason.RateLimited) {
                                    val now = System.currentTimeMillis()
                                    val deadline = rateLimits.recordRateLimit(
                                        rateLimitScope,
                                        route,
                                        failure.retryAtMillis,
                                        now
                                    )
                                    throw rateLimits.blockedException(source, deadline)
                                }
                                throw failure
                            }

                            rateLimits.clear(rateLimitScope, route)

                            val body = response.body
                            val range = if (response.code == 206) {
                                parseContentRange(response.header("Content-Range"))
                                    ?: throw invalidResumeResponse(source, tempFile)
                            } else {
                                null
                            }
                            if (range != null && range.start != existingBytes) {
                                throw invalidResumeResponse(source, tempFile)
                            }

                            val append = range != null
                            val resumedBytes = if (append) existingBytes else 0L
                            val responseSize = apkResponseSize(
                                range = range,
                                contentLength = body.contentLength(),
                                resumedBytes = resumedBytes,
                                previousSize = previousResume?.expectedSize
                            ) ?: throw invalidResumeResponse(source, tempFile)
                            val expectedSize = responseSize.fileSize
                            val byteBudget = ApkResponseByteBudget(responseSize.responseBytes)
                            if (expectedSize > 0L) {
                                cacheStore.checkDiskSpace((expectedSize - resumedBytes).coerceAtLeast(0L))
                            }

                            val validator = response.header("ETag")
                                ?: response.header("Last-Modified")
                                ?: previousResume?.validator?.takeIf { append }

                            // A server may ignore Range and return a replacement 200 response.
                            // Remove the old bytes before recording the new validator. If the
                            // process dies at any later point, old and new release bytes cannot be
                            // combined on the next resume.
                            prepareApkTempFileForResponse(tempFile, append)
                            if (validator != null) {
                                resumeStore.save(
                                    ApkResumeInfo(
                                        sourceId = source.id,
                                        endpointUrl = endpointUrl,
                                        expectedSize = expectedSize,
                                        validator = validator
                                    )
                                )
                            } else {
                                resumeStore.forgetProgress()
                            }

                            if (resumedBytes > 0L && expectedSize > 0L) {
                                progressCallback?.invoke(
                                    ((resumedBytes * 100L) / expectedSize).toInt()
                                )
                            }

                            body.byteStream().use { input ->
                                // Non-resume responses were already truncated above; always append
                                // after resume metadata is safely committed.
                                FileOutputStream(tempFile, true).use { output ->
                                    val buffer = ByteArray(APK_BUFFER_SIZE)
                                    var bytesRead: Int
                                    var totalBytesRead = resumedBytes
                                    var lastProgress = if (expectedSize > 0L) {
                                        ((resumedBytes * 100L) / expectedSize).toInt()
                                    } else {
                                        0
                                    }

                                    while (input.read(buffer).also { bytesRead = it } != -1) {
                                        if (!byteBudget.accept(bytesRead)) {
                                            throw invalidResumeResponse(source, tempFile)
                                        }
                                        output.write(buffer, 0, bytesRead)
                                        totalBytesRead += bytesRead
                                        if (expectedSize > 0L) {
                                            val progress = (
                                                (totalBytesRead * 100L) / expectedSize
                                                ).toInt().coerceIn(0, 100)
                                            if (progress != lastProgress) {
                                                lastProgress = progress
                                                progressCallback?.invoke(progress)
                                            }
                                        }
                                    }
                                }
                            }

                            if (!byteBudget.isComplete() ||
                                (expectedSize > 0L && tempFile.length() != expectedSize)
                            ) {
                                if (expectedSize > 0L && tempFile.length() > expectedSize) resumeStore.clear()
                                throw ApkDownloadException(
                                    message = "${source.id} download ended before all bytes arrived.",
                                    reason = ApkDownloadFailureReason.Incomplete,
                                    messageArgs = listOf(source.displayName),
                                    retryable = true,
                                    sourceId = source.id
                                )
                            }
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

    private fun invalidResumeResponse(
        source: ApkDownloadSource,
        tempFile: File
    ): ApkDownloadException {
        tempFile.delete()
        resumeStore.forgetProgress()
        return ApkDownloadException(
            message = "${source.id} returned an invalid resume response.",
            reason = ApkDownloadFailureReason.InvalidResume,
            messageArgs = listOf(source.displayName),
            retryable = true,
            sourceId = source.id
        )
    }
}
