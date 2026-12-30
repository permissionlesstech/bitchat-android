package com.bitchat.android

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class OptionalMicrophoneContractTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun `the manifest does not require a microphone`() {
        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        val optional = Regex(
            """<uses-feature\s+android:name="android\.hardware\.microphone"\s+android:required="false"\s*/>"""
        )
        assertTrue(optional.containsMatchIn(manifest))
    }
}
