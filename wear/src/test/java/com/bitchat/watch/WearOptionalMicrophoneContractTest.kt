package com.bitchat.watch

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class WearOptionalMicrophoneContractTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun manifestDoesNotRequireAMicrophone() {
        val manifest = File(root, "wear/src/main/AndroidManifest.xml").readText()
        val optional = Regex(
            """<uses-feature\s+android:name="android\.hardware\.microphone"\s+android:required="false"\s*/>"""
        )
        assertTrue(optional.containsMatchIn(manifest))
    }
}
