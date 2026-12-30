package com.bitchat.android.features.apk

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/** What a partial download needs to go on: where it came from, and proof that it is unchanged. */
internal data class ApkResumeInfo(
    val sourceId: String,
    val endpointUrl: String,
    val expectedSize: Long,
    val validator: String?
)

/** Keeps a partial download of the APK and its [ApkResumeInfo]. */
internal class ApkResumeStore(private val context: Context) {
    private companion object {
        const val TAG = "UniversalApk"
        const val PROGRESS_FILE_NAME = "download_progress.json"
        const val TEMP_FILE_NAME = "download_temp.apk"
    }

    val tempFile: File get() = File(apkCacheDir(context), TEMP_FILE_NAME)
    private val progressFile: File get() = File(apkCacheDir(context), PROGRESS_FILE_NAME)

    /** How much is there, in percent, or null if there is nothing to go on with. */
    fun progressPercent(): Int? {
        val tempFile = tempFile
        val resumeInfo = load()
        if (tempFile.exists() && resumeInfo != null) {
            val expectedSize = resumeInfo.expectedSize
            if (expectedSize > 0) {
                return ((tempFile.length() * 100) / expectedSize).toInt().coerceIn(0, 99)
            }
        }
        return null
    }

    fun save(info: ApkResumeInfo) {
        try {
            val json = JSONObject().apply {
                put("sourceId", info.sourceId)
                put("endpointUrl", info.endpointUrl)
                put("expectedSize", info.expectedSize)
                info.validator?.let { put("validator", it) }
            }
            progressFile.writeText(json.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Error saving resume info", e)
        }
    }

    fun load(): ApkResumeInfo? {
        return try {
            if (!progressFile.exists()) return null
            val json = JSONObject(progressFile.readText())
            val endpointUrl = json.optString("endpointUrl")
                .ifBlank { json.optString("url") }
            if (endpointUrl.isBlank()) return null
            ApkResumeInfo(
                sourceId = json.optString("sourceId")
                    .ifBlank { DefaultApkDownloadSources.GITHUB_ID },
                endpointUrl = endpointUrl,
                expectedSize = json.optLong("expectedSize", 0L),
                validator = json.optString("validator").takeIf { it.isNotBlank() }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error loading resume info", e)
            null
        }
    }

    fun clear() {
        tempFile.delete()
        progressFile.delete()
    }

    /** Without it, whatever is in [tempFile] is not gone on with. */
    fun forgetProgress() {
        progressFile.delete()
    }
}
