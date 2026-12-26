package com.bitchat.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RtlBidiHelperTest {

    @Test
    fun isolatesLtrChatTokens() {
        assertEquals("\u2066@alice\u2069", RtlBidiHelper.isolateLtr("@alice"))
        assertEquals("\u2066@alice#abcd\u2069", RtlBidiHelper.isolateLtr("@alice#abcd"))
        assertEquals("\u2066#9q8yy\u2069", RtlBidiHelper.isolateLtr("#9q8yy"))
        assertEquals("\u2066https://bitchat.free\u2069", RtlBidiHelper.isolateLtr("https://bitchat.free"))
    }

    @Test
    fun leavesEmptyStringUnchanged() {
        assertEquals("", RtlBidiHelper.isolateLtr(""))
    }

    @Test
    fun manifestDeclaresSupportsRtlTrue() {
        val candidates = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
        val manifest = candidates.first { it.exists() }.readText()
        assertTrue(manifest.contains("android:supportsRtl=\"true\""))
    }
}
