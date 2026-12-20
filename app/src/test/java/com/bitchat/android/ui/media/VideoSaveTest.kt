package com.bitchat.android.ui.media

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.Q], manifest = Config.NONE)
class VideoSaveTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("video-save-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun videoMimeTypeForNameMapsKnownExtensions() {
        assertEquals("video/mp4", videoMimeTypeForName("clip_123.mp4"))
        assertEquals("video/webm", videoMimeTypeForName("clip_123.WEBM"))
        assertEquals("video/quicktime", videoMimeTypeForName("clip_123.mov"))
        assertEquals("video/x-matroska", videoMimeTypeForName("clip_123.mkv"))
        assertEquals("video/mp4", videoMimeTypeForName("video_no_ext"))
    }

    @Test
    fun saveVideoToGalleryRejectsMissingOrEmptyFileWithoutInserting() {
        val resolver = mock<ContentResolver>()
        val context = mock<Context>()
        whenever(context.contentResolver).thenReturn(resolver)

        val missing = File(tempDir, "missing.mp4")
        assertFalse(saveVideoToGallery(context, missing.absolutePath))

        val empty = File(tempDir, "empty.mp4").apply { writeBytes(ByteArray(0)) }
        assertFalse(saveVideoToGallery(context, empty.absolutePath))

        verify(resolver, never()).insert(any(), anyOrNull())
    }

    @Test
    fun saveVideoToGalleryCopiesBytesAndClearsPendingFlag() {
        val payload = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6D, 0x70, 0x34, 0x32)
        val source = File(tempDir, "clip_test.mp4").apply { writeBytes(payload) }
        val insertedUri = Uri.parse("content://media/external/video/media/42")
        val output = ByteArrayOutputStream()

        val resolver = mock<ContentResolver>()
        val context = mock<Context>()
        whenever(context.contentResolver).thenReturn(resolver)
        whenever(resolver.insert(eq(MediaStore.Video.Media.EXTERNAL_CONTENT_URI), any())).thenReturn(insertedUri)
        whenever(resolver.openOutputStream(insertedUri)).thenReturn(output)

        assertTrue(saveVideoToGallery(context, source.absolutePath))
        assertArrayEquals(payload, output.toByteArray())

        val insertValues = argumentCaptor<ContentValues>()
        verify(resolver).insert(eq(MediaStore.Video.Media.EXTERNAL_CONTENT_URI), insertValues.capture())
        assertEquals("clip_test.mp4", insertValues.firstValue.getAsString(MediaStore.Video.Media.DISPLAY_NAME))
        assertEquals("video/mp4", insertValues.firstValue.getAsString(MediaStore.Video.Media.MIME_TYPE))
        assertEquals(1, insertValues.firstValue.getAsInteger(MediaStore.Video.Media.IS_PENDING))

        val updateValues = argumentCaptor<ContentValues>()
        verify(resolver).update(eq(insertedUri), updateValues.capture(), eq(null), eq(null))
        assertEquals(0, updateValues.firstValue.getAsInteger(MediaStore.Video.Media.IS_PENDING))
    }

    @Test
    fun saveVideoToGalleryDeletesPendingRowWhenStreamFails() {
        val source = File(tempDir, "clip_fail.mp4").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val insertedUri = Uri.parse("content://media/external/video/media/99")

        val resolver = mock<ContentResolver>()
        val context = mock<Context>()
        whenever(context.contentResolver).thenReturn(resolver)
        whenever(resolver.insert(eq(MediaStore.Video.Media.EXTERNAL_CONTENT_URI), any())).thenReturn(insertedUri)
        whenever(resolver.openOutputStream(insertedUri)).thenReturn(null)

        assertFalse(saveVideoToGallery(context, source.absolutePath))
        verify(resolver).delete(insertedUri, null, null)
    }
}
