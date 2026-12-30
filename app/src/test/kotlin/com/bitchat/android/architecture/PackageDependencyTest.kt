package com.bitchat.android.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Keeps the app's packages in layers: screens use the code below them, never the other way round. */
class PackageDependencyTest {

    private val sources = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
        .resolve("app/src/main/java/com/bitchat/android")

    @Test
    fun `nothing below the screens knows about them`() {
        val violations = NO_UI.flatMap { name ->
            val folder = File(sources, name)
            assertEquals("$name is still a package", true, folder.isDirectory)
            folder.walk().filter { it.extension == "kt" }.filter { UI_REFERENCE in it.readText() }
                .map { it.relativeTo(sources).invariantSeparatorsPath }
        }
        assertEquals(emptyList<String>(), violations.sorted())
    }

    private companion object {
        const val UI_REFERENCE = "com.bitchat.android.ui."

        /** `hotspot`, `navigation` and `onboarding` have screens of their own. */
        val NO_UI = listOf(
            "bridge", "chat", "features", "geohash", "groups", "language", "mesh",
            "nostr", "notices", "panic", "service", "services", "util", "wifiaware"
        )
    }
}
