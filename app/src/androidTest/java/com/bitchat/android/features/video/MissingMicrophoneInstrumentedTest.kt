package com.bitchat.android.features.video

import android.Manifest
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.bitchat.android.features.voice.VoiceRecorder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Without the permission Android refuses to open the microphone, which to the app is the same as
 * a device that has none.
 */
class MissingMicrophoneInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "missing-microphone-test")

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun assumeNoMicrophone() = assumeTrue(
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
    )

    @Test
    fun theAppInstallsWithoutAMicrophone() {
        val features = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_CONFIGURATIONS).reqFeatures.orEmpty()
        val microphone = features.single { it.name == PackageManager.FEATURE_MICROPHONE }
        assertEquals(0, microphone.flags and FeatureInfo.FLAG_REQUIRED)
    }

    @Test
    fun aVideoIsRecordedWithoutSound() {
        assumeNoMicrophone()
        val capture = LiveVideoCapture(directory, target = null, LiveVideoQuality.CLIP, audioEnabled = true)
        try {
            assertNotNull(capture.start())
            assertFalse(capture.hasAudio)
        } finally {
            capture.stop(canceled = true)
        }
    }

    @Test
    fun aVoiceNoteThatCannotStartLeavesNoFile() {
        assumeNoMicrophone()
        val notes = File(context.filesDir, "voicenotes/outgoing")
        val before = notes.list().orEmpty().toSet()

        assertNull(VoiceRecorder(context).start())

        assertEquals(before, notes.list().orEmpty().toSet())
    }
}
