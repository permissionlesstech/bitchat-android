package com.bitchat.android.features.apk

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.bitchat.android.BuildConfig
import java.io.File
import java.security.MessageDigest

/** Decides whether an APK is signed by BitChat, so that it may be shared under that name. */
internal class ApkSignatureVerifier(private val context: Context) {
    private companion object {
        const val TAG = "UniversalApk"
    }

    /**
     * Verify the downloaded APK against either the running app's signing lineage
     * or the pinned release certificate. The latter supports Play installs when
     * downloadable artifacts use a separate, explicitly trusted release key.
     */
    fun verifyApkSignature(apkFile: File): Boolean {
        return try {
            val packageInfo = context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, signingFlags())
                ?: run {
                    Log.e(TAG, "Could not parse APK for signature verification")
                    return false
                }
            val apkCerts = signatureDigests(packageInfo)
            if (apkCerts.isEmpty()) {
                Log.e(TAG, "No signatures found in downloaded APK")
                return false
            }

            val ownCerts = signatureDigests(
                context.packageManager.getPackageInfo(context.packageName, signingFlags())
            )
            // Every mirror must serve the same official release-signed APK.
            // The BuildConfig field keeps its historical name for configuration compatibility.
            val pinnedReleaseCert = normalizeCertificateDigest(
                BuildConfig.GITHUB_RELEASE_CERT_SHA256
            )
            val trustedCerts = ownCerts + listOfNotNull(pinnedReleaseCert)

            // Debug builds may use a different local signing key, but still
            // require the downloaded artifact itself to be signed. Production
            // builds must match either this installation's signing lineage or
            // the explicitly pinned release certificate.
            if (BuildConfig.DEBUG && pinnedReleaseCert == null) {
                Log.w(TAG, "Debug build has no pinned release certificate; accepting signed APK")
                return true
            }

            if (trustedCerts.isEmpty()) {
                Log.e(TAG, "No trusted APK signing certificates are configured")
                return false
            }

            val matches = apkCerts.intersect(trustedCerts).isNotEmpty()
            if (!matches) {
                Log.e(TAG, "Signature mismatch!")
                Log.e(TAG, "Trusted cert(s): $trustedCerts")
                Log.e(TAG, "APK cert(s): $apkCerts")
            }
            matches
        } catch (e: Exception) {
            Log.e(TAG, "Error verifying APK signature", e)
            false
        }
    }

    private fun signingFlags(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
    }

    private fun signatureDigests(packageInfo: android.content.pm.PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = packageInfo.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            packageInfo.signatures
        }
        if (signatures.isNullOrEmpty()) return emptySet()

        val digest = MessageDigest.getInstance("SHA-256")
        return signatures.map { sig ->
            digest.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun normalizeCertificateDigest(value: String): String? {
        return value
            .replace(":", "")
            .trim()
            .lowercase()
            .takeIf { it.matches(Regex("[a-f0-9]{64}")) }
    }
}
