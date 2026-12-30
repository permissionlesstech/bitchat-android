package com.bitchat.android.features.voice

import android.app.Application
import android.media.MediaRecorder
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [VoiceRecorderRobolectricTest.NoMicrophone::class]
)
class VoiceRecorderRobolectricTest {
    /** As on a device without a microphone: the file is there before the recording fails. */
    @Implements(MediaRecorder::class)
    class NoMicrophone {
        @Implementation
        fun setAudioSource(source: Int) = Unit

        @Implementation
        fun setOutputFormat(format: Int) = Unit

        @Implementation
        fun setAudioEncoder(encoder: Int) = Unit

        @Implementation
        fun setAudioChannels(channels: Int) = Unit

        @Implementation
        fun setAudioSamplingRate(rate: Int) = Unit

        @Implementation
        fun setAudioEncodingBitRate(rate: Int) = Unit

        @Implementation
        fun setOutputFile(path: String) {
            File(path).createNewFile()
            created++
        }

        @Implementation
        fun prepare() = Unit

        @Implementation
        fun start(): Unit = throw IllegalStateException("start failed")

        @Implementation
        fun release() {
            released++
        }
    }

    @Before
    fun reset() {
        created = 0
        released = 0
    }

    @Test
    fun `a voice note that cannot start leaves nothing behind`() {
        val context = RuntimeEnvironment.getApplication()

        assertNull(VoiceRecorder(context).start())

        assertEquals(1, created)
        assertEquals(1, released)
        assertEquals(emptyList<String>(), File(context.filesDir, "voicenotes/outgoing").list().orEmpty().toList())
    }

    private companion object {
        var created = 0
        var released = 0
    }
}
