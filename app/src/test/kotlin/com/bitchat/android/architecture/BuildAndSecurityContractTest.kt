package com.bitchat.android.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Enforces repository-wide build, reproducible-release, R8/ProGuard, Arti native-lib, and
 * fail-closed security/panic-wipe invariants derived from historical regressions.
 */
class BuildAndSecurityContractTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private fun read(relativePath: String): String {
        val file = File(root, relativePath)
        assertTrue("Missing expected file: $relativePath", file.isFile)
        return file.readText()
    }

    private fun readCode(relativePath: String): String =
        read(relativePath)
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .lineSequence()
            .map { it.substringBefore("//") }
            .joinToString("\n")

    private fun parseHeapMb(gradleCode: String): Int? {
        val match = Regex("""maxHeapSize\s*=\s*"(\d+)([gGmM])"""").find(gradleCode) ?: return null
        val amount = match.groupValues[1].toInt()
        return if (match.groupValues[2].equals("g", ignoreCase = true)) amount * 1024 else amount
    }

    @Test
    fun `android lint fails the build on errors across every module`() {
        assertTrue("Shared lint.xml must exist at repo root", File(root, "lint.xml").isFile)
        listOf(
            "app/build.gradle.kts",
            "wear/build.gradle.kts",
            "build-logic/convention/src/main/kotlin/AndroidLibraryConventionPlugin.kt",
        ).forEach { path ->
            val content = readCode(path)
            assertTrue("$path must set abortOnError = true", content.contains("abortOnError = true"))
            assertFalse("$path must not silently ignore lint errors", content.contains("abortOnError = false"))
            assertTrue("$path must use shared lint.xml", content.contains("lint.xml"))
        }
    }

    @Test
    fun `reproducible release and 16 KB alignment settings stay intact`() {
        val rootBuild = readCode("build.gradle.kts")
        assertTrue("Strict dependency locking must stay enabled", rootBuild.contains("LockMode.STRICT"))
        assertTrue("ArtProfile tasks must stay disabled", rootBuild.contains("ArtProfile"))
        val targetGuard = Regex("""targetSdk\s*\?:\s*0\)\s*>=\s*(\d+)""").find(rootBuild)?.groupValues?.get(1)?.toInt()
        assertTrue("Root build must enforce targetSdk >= 36", (targetGuard ?: 0) >= 36)

        val appBuild = readCode("app/build.gradle.kts")
        assertTrue("16 KB alignment requires useLegacyPackaging = false", appBuild.contains("useLegacyPackaging = false"))
        assertTrue("Compose group mapping must stay disabled", appBuild.contains("includeComposeMappingFile.set(false)"))
        assertTrue("dependenciesInfo.includeInApk must stay false", appBuild.contains("includeInApk = false"))
        assertTrue("dependenciesInfo.includeInBundle must stay false", appBuild.contains("includeInBundle = false"))
        assertTrue("vcsInfo.include must stay false", appBuild.contains("include = false"))
        val appHeapMb = parseHeapMb(appBuild)
        assertTrue("App unit tests must keep >= 2g Robolectric heap", (appHeapMb ?: 0) >= 2048)

        val wearBuild = readCode("wear/build.gradle.kts")
        assertTrue("Wear must keep Compose mapping disabled", wearBuild.contains("includeComposeMappingFile.set(false)"))
        assertTrue("Wear must keep shipped applicationId", wearBuild.contains("applicationId = \"com.bitchat.droid\""))
        val wearMinSdk = Regex("""\bminSdk\s*=\s*(\d+)""").find(wearBuild)?.groupValues?.get(1)?.toInt()
        assertTrue("Wear minSdk must remain >= 33 for location-free BLE", (wearMinSdk ?: 0) >= 33)

        val composeConvention = readCode(
            "build-logic/convention/src/main/kotlin/AndroidLibraryComposeConventionPlugin.kt"
        )
        assertTrue(
            "Compose library convention must disable group mapping",
            composeConvention.contains("includeComposeMappingFile.set(false)")
        )

        listOf("app", "wear", "core/domain", "core/designsystem", "core/tor", "core/mesh").forEach { module ->
            assertTrue(
                "Missing Gradle lockfile for :$module",
                File(root, "$module/gradle.lockfile").isFile
            )
        }
    }

    @Test
    fun `proguard rules retain critical R8 reflection and serialization targets`() {
        val appPro = read("app/proguard-rules.pro")
        listOf(
            "@com.google.gson.annotations.SerializedName",
            "androidx.room.RoomDatabase",
            "com.google.firebase.components.ComponentRegistrar",
            "android.location.LocationListener",
            "info.guardianproject.arti.**",
        ).forEach { rule ->
            assertTrue("app/proguard-rules.pro missing critical rule: $rule", appPro.contains(rule))
        }

        val wearPro = read("wear/proguard-rules.pro")
        assertTrue(
            "wear/proguard-rules.pro must retain @SerializedName fields",
            wearPro.contains("@com.google.gson.annotations.SerializedName")
        )

        val meshConsumerPro = read("core/mesh/consumer-rules.pro")
        assertTrue(
            "core/mesh/consumer-rules.pro must keep SeenMessageStore payload",
            meshConsumerPro.contains("SeenMessageStore")
        )
    }

    @Test
    fun `arti native libraries match SHA256SUMS inventory paths`() {
        val sums = read("tools/arti-build/SHA256SUMS").lines().filter { it.isNotBlank() }
        assertEquals("Expected all 4 Android ABI Arti libraries", 4, sums.size)
        sums.forEach { line ->
            val path = line.trim().split(Regex("\\s+")).last()
            assertTrue("Arti library path must target core/tor jniLibs: $path", path.startsWith("core/tor/src/main/jniLibs/"))
            assertTrue("Arti native library missing on disk: $path", File(root, path).isFile)
        }
    }

    @Test
    fun `panic startup wipe fail-closed gates and Tor sentinel remain wired`() {
        listOf(
            "app/src/main/java/com/bitchat/android/MainActivity.kt",
            "app/src/main/java/com/bitchat/android/service/MeshForegroundService.kt",
            "app/src/main/java/com/bitchat/android/service/BootCompletedReceiver.kt",
            "app/src/main/java/com/bitchat/android/service/ConversationNotificationReceiver.kt",
            "app/src/main/java/com/bitchat/android/util/ApkDownloadWorker.kt",
        ).forEach { path ->
            assertTrue(
                "$path must check StartupWipe.isIncompleteOnLaunch",
                read(path).contains("StartupWipe.isIncompleteOnLaunch")
            )
        }

        val mainActivity = read("app/src/main/java/com/bitchat/android/MainActivity.kt")
        assertTrue("MainActivity must disable recents screenshots", mainActivity.contains("setRecentsScreenshotEnabled(false)"))
        assertTrue("MainActivity must guard FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY", mainActivity.contains("FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY"))

        // Verify ArtiTorManager fails closed to an unbindable loopback sentinel (port 0) before init/on shutdown
        val artiTor = read("core/tor/src/main/java/com/bitchat/android/net/ArtiTorManager.kt")
        assertTrue(
            "ArtiTorManager must keep FAIL_CLOSED_SOCKS_ADDRESS sentinel on loopback port 0",
            artiTor.contains("FAIL_CLOSED_SOCKS_ADDRESS") &&
                artiTor.contains("InetSocketAddress(InetAddress.getLoopbackAddress(), 0)")
        )
    }
}
