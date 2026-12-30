package com.bitchat.android.features.apk

import com.bitchat.android.net.OkHttpProvider
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.File
import java.io.FileOutputStream

/** One request for the APK: where it goes, and how much of the file was there before it. */
internal class ApkTransfer(
    val source: ApkDownloadSource,
    val rateLimitScope: String,
    val route: OkHttpProvider.Route,
    val endpointUrl: String,
    val tempFile: File,
    val existingBytes: Long,
    val previousResume: ApkResumeInfo?,
    val progressCallback: ((Int) -> Unit)?
)

/** Checks the response to an [ApkTransfer] and adds its bytes to the temporary file. */
internal class ApkResponseReceiver(
    private val resumeStore: ApkResumeStore,
    private val cacheStore: ApkCacheStore,
    private val rateLimits: ApkRateLimitStore
) {
    fun requireHttps(transfer: ApkTransfer, response: Response) {
        if (!response.request.url.isHttps) {
            throw ApkDownloadException(
                message = "${transfer.source.id} redirected to an insecure URL.",
                reason = ApkDownloadFailureReason.InsecureRedirect,
                messageArgs = listOf(transfer.source.displayName),
                retryable = false,
                sourceId = transfer.source.id
            )
        }
    }

    /** For a 416: fine if there was nothing left to send, or else the partial file is no good. */
    fun requireAlreadyComplete(transfer: ApkTransfer, response: Response) {
        val total = parseUnsatisfiedContentRangeTotal(
            response.header("Content-Range")
        )
        if (total != null && total == transfer.existingBytes && transfer.tempFile.length() == total) return
        resumeStore.clear()
        throw ApkDownloadException(
            message = "${transfer.source.id} rejected the saved download position.",
            reason = ApkDownloadFailureReason.ResumeRejected,
            messageArgs = listOf(transfer.source.displayName),
            retryable = true,
            sourceId = transfer.source.id,
            httpCode = response.code
        )
    }

    /** Resume metadata is committed before bytes are appended. */
    fun receive(transfer: ApkTransfer, response: Response) {
        requireSuccess(transfer, response)
        rateLimits.clear(transfer.rateLimitScope, transfer.route)

        val body = response.body
        val range = acceptedRange(transfer, response)
        val append = range != null
        val resumedBytes = if (append) transfer.existingBytes else 0L
        val responseSize = apkResponseSize(
            range = range,
            contentLength = body.contentLength(),
            resumedBytes = resumedBytes,
            previousSize = transfer.previousResume?.expectedSize
        ) ?: throw invalidResumeResponse(transfer)
        val expectedSize = responseSize.fileSize
        val byteBudget = ApkResponseByteBudget(responseSize.responseBytes)
        if (expectedSize > 0L) {
            cacheStore.checkDiskSpace((expectedSize - resumedBytes).coerceAtLeast(0L))
        }

        prepareTempFile(transfer, response, append, expectedSize)
        copyBody(transfer, body, byteBudget, resumedBytes, expectedSize)
        requireAllBytes(transfer, byteBudget, expectedSize)
    }

    private fun requireSuccess(transfer: ApkTransfer, response: Response) {
        if (response.isSuccessful) return
        val failure = ApkDownloadHttpErrors.fromResponse(
            source = transfer.source,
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
                transfer.rateLimitScope,
                transfer.route,
                failure.retryAtMillis,
                now
            )
            throw rateLimits.blockedException(transfer.source, deadline)
        }
        throw failure
    }

    /** The part of the file that the server sends, or null if it starts over with all of it. */
    private fun acceptedRange(transfer: ApkTransfer, response: Response): ContentRange? {
        if (response.code != 206) return null
        val range = parseContentRange(response.header("Content-Range"))
            ?: throw invalidResumeResponse(transfer)
        if (range.start != transfer.existingBytes) {
            throw invalidResumeResponse(transfer)
        }
        return range
    }

    private fun prepareTempFile(
        transfer: ApkTransfer,
        response: Response,
        append: Boolean,
        expectedSize: Long
    ) {
        val validator = response.header("ETag")
            ?: response.header("Last-Modified")
            ?: transfer.previousResume?.validator?.takeIf { append }

        // A server may ignore Range and return a replacement 200 response.
        // Remove the old bytes before recording the new validator. If the
        // process dies at any later point, old and new release bytes cannot be
        // combined on the next resume.
        prepareApkTempFileForResponse(transfer.tempFile, append)
        if (validator != null) {
            resumeStore.save(
                ApkResumeInfo(
                    sourceId = transfer.source.id,
                    endpointUrl = transfer.endpointUrl,
                    expectedSize = expectedSize,
                    validator = validator
                )
            )
        } else {
            resumeStore.forgetProgress()
        }
    }

    private fun copyBody(
        transfer: ApkTransfer,
        body: ResponseBody,
        byteBudget: ApkResponseByteBudget,
        resumedBytes: Long,
        expectedSize: Long
    ) {
        if (resumedBytes > 0L && expectedSize > 0L) {
            transfer.progressCallback?.invoke(
                ((resumedBytes * 100L) / expectedSize).toInt()
            )
        }

        body.byteStream().use { input ->
            // Non-resume responses were already truncated; always append
            // after resume metadata is safely committed.
            FileOutputStream(transfer.tempFile, true).use { output ->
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
                        throw invalidResumeResponse(transfer)
                    }
                    output.write(buffer, 0, bytesRead)
                    totalBytesRead += bytesRead
                    if (expectedSize > 0L) {
                        val progress = (
                            (totalBytesRead * 100L) / expectedSize
                            ).toInt().coerceIn(0, 100)
                        if (progress != lastProgress) {
                            lastProgress = progress
                            transfer.progressCallback?.invoke(progress)
                        }
                    }
                }
            }
        }
    }

    private fun requireAllBytes(
        transfer: ApkTransfer,
        byteBudget: ApkResponseByteBudget,
        expectedSize: Long
    ) {
        val tempFile = transfer.tempFile
        if (!byteBudget.isComplete() ||
            (expectedSize > 0L && tempFile.length() != expectedSize)
        ) {
            if (expectedSize > 0L && tempFile.length() > expectedSize) resumeStore.clear()
            throw ApkDownloadException(
                message = "${transfer.source.id} download ended before all bytes arrived.",
                reason = ApkDownloadFailureReason.Incomplete,
                messageArgs = listOf(transfer.source.displayName),
                retryable = true,
                sourceId = transfer.source.id
            )
        }
    }

    private fun invalidResumeResponse(transfer: ApkTransfer): ApkDownloadException {
        transfer.tempFile.delete()
        resumeStore.forgetProgress()
        return ApkDownloadException(
            message = "${transfer.source.id} returned an invalid resume response.",
            reason = ApkDownloadFailureReason.InvalidResume,
            messageArgs = listOf(transfer.source.displayName),
            retryable = true,
            sourceId = transfer.source.id
        )
    }
}
